package com.phoneserver.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.phoneserver.app.core.DbCore;
import com.phoneserver.app.core.HistoryCore;
import com.phoneserver.app.core.PayOutboxCore;
import com.phoneserver.app.core.SearchCore;
import com.phoneserver.app.core.SiteStore;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * v4.1 stage 2: global search + notification centre.
 *
 * Search covers sites / domains / databases / payment orders /
 * logs / settings, built from what the user actually has.
 * The notification centre unifies server/site/payment
 * anomalies, backup failures, network drops and security
 * warnings from persisted history plus current-state alerts,
 * with read state. Tapping a result goes to the exact page.
 */
public final class SearchNotifyUi {

    public interface Nav {
        void go(String target);
    }

    private SearchNotifyUi() { }

    static final String PREF_READ = "notify_center_read_ids";

    // ---- global search ------------------------------------------------

    public static void showSearch(Activity activity, Nav nav) {
        List<SearchCore.Item> index = buildIndex(activity);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = UiKit.dp(activity, 20);
        box.setPadding(pad, UiKit.dp(activity, 8), pad,
                UiKit.dp(activity, 8));
        EditText query = new EditText(activity);
        query.setHint("搜网站、域名、数据库、订单、日志、设置");
        query.setSingleLine(true);
        UiKit.styleInput(activity, query);
        box.addView(query);
        LinearLayout results = new LinearLayout(activity);
        results.setOrientation(LinearLayout.VERTICAL);
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(results, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams scrollLp =
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        UiKit.dp(activity, 420));
        scrollLp.topMargin = UiKit.dp(activity, 8);
        scroll.setLayoutParams(scrollLp);
        box.addView(scroll);

        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle("全局搜索")
                .setView(box)
                .setNegativeButton("关闭", null)
                .create();
        Runnable render = () -> {
            results.removeAllViews();
            List<SearchCore.Item> found = SearchCore.search(index,
                    query.getText().toString(), 60);
            if (found.isEmpty()) {
                TextView tv = UiKit.label(activity,
                        "没搜到。换个关键词试试，比如网站名、"
                                + "订单号、备份、收款。",
                        13.5f, false, UiKit.textMuted(activity));
                tv.setSingleLine(false);
                tv.setPadding(0, UiKit.dp(activity, 10), 0, 0);
                results.addView(tv);
                return;
            }
            for (SearchCore.Item item : found) {
                TextView tv = UiKit.label(activity,
                        "[" + item.category + "] " + item.title
                                + (item.detail.isEmpty() ? ""
                                        : "\n" + item.detail),
                        13.5f, false, UiKit.textPrimary(activity));
                tv.setSingleLine(false);
                tv.setPadding(UiKit.dp(activity, 12),
                        UiKit.dp(activity, 10),
                        UiKit.dp(activity, 12),
                        UiKit.dp(activity, 10));
                tv.setBackground(UiKit.glass(activity, 14));
                LinearLayout.LayoutParams lp =
                        new LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.topMargin = UiKit.dp(activity, 8);
                tv.setLayoutParams(lp);
                tv.setClickable(true);
                tv.setFocusable(true);
                tv.setOnClickListener(v -> {
                    dialog.dismiss();
                    nav.go(item.target);
                });
                UiKit.pressable(tv);
                results.addView(tv);
            }
        };
        query.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s,
                    int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s,
                    int a, int b, int c) { render.run(); }
            @Override public void afterTextChanged(Editable s) { }
        });
        dialog.show();
        render.run();
    }

    static List<SearchCore.Item> buildIndex(Activity activity) {
        List<SearchCore.Item> index = new ArrayList<>();
        try {
            SiteStore store = new SiteStore(activity.getFilesDir(),
                    AppState.phpRuntimeAvailable(activity),
                    AppState.javaRuntimeAvailable(activity));
            for (SiteStore.Site site : store.listSites()) {
                index.add(new SearchCore.Item(SearchCore.CAT_SITE,
                        site.name, site.typeLabel, "sites"));
                try {
                    for (DbCore.DbFile db : DbCore
                            .preferLiveDatabases(DbCore.discover(
                                    store.siteDirOf(site),
                                    site.filesDir, site.dataDir))) {
                        index.add(new SearchCore.Item(
                                SearchCore.CAT_DATABASE,
                                db.file.getName(),
                                site.name + " 的数据库", "sites-db"));
                    }
                } catch (Throwable ignored) { }
            }
        } catch (Throwable ignored) { }
        String domain = AppState.customDomain(activity);
        if (domain != null && !domain.isEmpty()) {
            index.add(new SearchCore.Item(SearchCore.CAT_DOMAIN,
                    domain, "固定域名", "sites-domain"));
        }
        String tunnel = ServerService.tunnelUrl();
        if (tunnel != null && !tunnel.isEmpty()) {
            index.add(new SearchCore.Item(SearchCore.CAT_DOMAIN,
                    tunnel, "当前外网网址", "home-address"));
        }
        try {
            for (PayOutboxCore.Event e :
                    PayWatch.outboxEvents(activity)) {
                String title = e.channelLabel() + " ¥"
                        + e.amountYuan()
                        + (e.orderNo == null || e.orderNo.isEmpty()
                                ? "" : " 订单 " + e.orderNo);
                index.add(new SearchCore.Item(SearchCore.CAT_ORDER,
                        title,
                        com.phoneserver.app.core.PayAnalyticsCore
                                .stateLabel(e),
                        "pay"));
            }
        } catch (Throwable ignored) { }
        try {
            List<String> logs = AppState.readLogLines(activity, 100);
            for (int i = logs.size() - 1; i >= 0; i--) {
                String line = logs.get(i).trim();
                if (line.isEmpty()) continue;
                index.add(new SearchCore.Item(SearchCore.CAT_LOG,
                        line.length() > 80
                                ? line.substring(0, 80) + "…" : line,
                        "运行记录", "monitor-logs"));
                if (index.size() > 300) break;
            }
        } catch (Throwable ignored) { }
        index.addAll(SearchCore.settingItems());
        return index;
    }

    // ---- notification centre ---------------------------------------------

    public static List<SearchCore.Notice> currentNotices(
            Activity activity) {
        List<SearchCore.Notice> current = new ArrayList<>();
        long now = System.currentTimeMillis();
        try {
            PayOutboxCore.Stats stats = PayWatch.payStats(activity);
            if (stats.manual > 0) {
                current.add(SearchCore.currentAlert(
                        SearchCore.N_PAY,
                        "有 " + stats.manual
                                + " 笔收款待人工处理，点收款页处理。",
                        now));
            }
            if (stats.failed > 0) {
                current.add(SearchCore.currentAlert(
                        SearchCore.N_PAY,
                        "有 " + stats.failed
                                + " 笔收款回调失败，会自动重试，"
                                + "到账记录不会丢。", now));
            }
        } catch (Throwable ignored) { }
        if (ServerService.tunnelState()
                == ServerService.TunnelState.FAILED) {
            current.add(SearchCore.currentAlert(
                    SearchCore.N_NETWORK,
                    "外网通道连不上，别人暂时打不开网站。"
                            + "关 VPN 或在工作台重开外网试试。", now));
        }
        String err = ServerService.lastError();
        if (!ServerService.isRunning() && err != null
                && !err.isEmpty()) {
            current.add(SearchCore.currentAlert(
                    SearchCore.N_SERVER,
                    "服务器上次启动失败：" + err, now));
        }
        List<SearchCore.Notice> history =
                SearchCore.noticesFromHistory(
                        HistoryLog.readLines(activity,
                                HistoryCore.MAX_LINES), 60);
        return SearchCore.merge(current, history, 60);
    }

    public static int unreadCount(Activity activity) {
        return SearchCore.unreadCount(currentNotices(activity),
                SearchCore.decodeReadIds(AppState.safeString(
                        activity, PREF_READ, "")));
    }

    public static void showNotifications(Activity activity,
                                         Nav nav) {
        List<SearchCore.Notice> notices = currentNotices(activity);
        Set<String> readIds = SearchCore.decodeReadIds(
                AppState.safeString(activity, PREF_READ, ""));
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = UiKit.dp(activity, 20);
        box.setPadding(pad, UiKit.dp(activity, 8), pad,
                UiKit.dp(activity, 8));
        LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        if (notices.isEmpty()) {
            TextView tv = UiKit.label(activity,
                    "暂无通知。服务器、网站、收款异常、备份失败、"
                            + "网络中断和安全警告会统一记在这里。",
                    13.5f, false, UiKit.textMuted(activity));
            tv.setSingleLine(false);
            list.addView(tv);
        }
        SimpleDateFormat fmt = new SimpleDateFormat("MM-dd HH:mm",
                Locale.ROOT);
        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle("通知中心")
                .setView(wrapScroll(activity, box, list))
                .setPositiveButton("全部标为已读", (d, w) -> {
                    for (SearchCore.Notice n : notices) {
                        readIds.add(n.id);
                    }
                    AppState.prefs(activity).edit().putString(
                            PREF_READ,
                            SearchCore.encodeReadIds(readIds))
                            .apply();
                    UiKit.toast(activity, "已全部标为已读。");
                })
                .setNegativeButton("关闭", null)
                .create();
        for (SearchCore.Notice n : notices) {
            boolean unread = !readIds.contains(n.id);
            TextView tv = UiKit.label(activity,
                    (unread ? "● " : "") + "[" + n.category + "] "
                            + n.title + "\n"
                            + fmt.format(new Date(n.atMs)),
                    13.5f, unread, UiKit.textPrimary(activity));
            tv.setSingleLine(false);
            tv.setPadding(UiKit.dp(activity, 12),
                    UiKit.dp(activity, 10), UiKit.dp(activity, 12),
                    UiKit.dp(activity, 10));
            tv.setBackground(UiKit.glass(activity, 14));
            LinearLayout.LayoutParams lp =
                    new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = UiKit.dp(activity, 8);
            tv.setLayoutParams(lp);
            tv.setClickable(true);
            tv.setFocusable(true);
            tv.setOnClickListener(v -> {
                readIds.add(n.id);
                AppState.prefs(activity).edit().putString(
                        PREF_READ,
                        SearchCore.encodeReadIds(readIds)).apply();
                dialog.dismiss();
                nav.go(targetFor(n.category));
            });
            UiKit.pressable(tv);
            list.addView(tv);
        }
        // Notification switches stay reachable from here.
        Button switches = UiKit.smallButton(activity,
                "通知开关设置");
        switches.setSingleLine(false);
        switches.setOnClickListener(v -> {
            dialog.dismiss();
            nav.go("notify-switches");
        });
        list.addView(switches);
        dialog.show();
    }

    private static ScrollView wrapScroll(Activity activity,
                                         LinearLayout box,
                                         LinearLayout list) {
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(list, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        box.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                UiKit.dp(activity, 460)));
        ScrollView outer = new ScrollView(activity);
        outer.addView(box, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        return outer;
    }

    private static String targetFor(String category) {
        if (SearchCore.N_PAY.equals(category)) return "pay";
        if (SearchCore.N_BACKUP.equals(category)) {
            return "sites-backup";
        }
        if (SearchCore.N_SECURITY.equals(category)) return "ai";
        if (SearchCore.N_NETWORK.equals(category)) {
            return "home-address";
        }
        return "monitor-logs";
    }
}
