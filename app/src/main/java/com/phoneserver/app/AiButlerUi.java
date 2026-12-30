package com.phoneserver.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import com.phoneserver.app.core.AiDiagCore;
import com.phoneserver.app.core.DbCore;
import com.phoneserver.app.core.HistoryCore;
import com.phoneserver.app.core.PayOutboxCore;
import com.phoneserver.app.core.SiteConfig;
import com.phoneserver.app.core.SiteStore;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * v4.0.0 「AI 智能管家」— independent, read-only diagnosis entry
 * (工作台 / 监控→监控记录).
 *
 * Boundaries:
 *  - Default OFF. The user may configure their OWN OpenAI-
 *    compatible API address / model / key. The key is stored
 *    via SecureStore (Android Keystore AES-GCM), never shown
 *    back, and only sent as the Authorization header to the
 *    address the user typed, when they tap 「AI 诊断」.
 *  - Read-only whitelist snapshot only (AiDiagCore.Snapshot):
 *    state categories, booleans and counts plus sanitized
 *    history/log lines. This class reads no other secret —
 *    presence checks (SecureStore.has) only, never values —
 *    and contains no call that starts, stops, restarts,
 *    edits, confirms or deletes anything. Suggestions are
 *    steps for the human.
 *  - Local rules always answer first, with no AI configured.
 *    AI failure only loses the AI paragraph; the server,
 *    tunnel and payments never depend on this dialog.
 */
public final class AiButlerUi {

    private AiButlerUi() { }

    static final String PREF_ENABLED = "ai_butler_enabled";
    static final String PREF_LAST_AT = "ai_butler_last_at";
    static final String PREF_LAST_STATUS = "ai_butler_last_status";

    /** Workbench card line: last diagnosis time + outcome, or an
        honest empty state. Read-only; never triggers a diagnosis. */
    public static String lastDiagnosisLine(Activity a) {
        long at = AppState.safeLong(a, PREF_LAST_AT, 0);
        if (at <= 0) return "还没有检查过。点开就能看现在的状态。";
        String when = new java.text.SimpleDateFormat("MM-dd HH:mm",
                java.util.Locale.ROOT).format(new java.util.Date(at));
        String status = AppState.safeString(a, PREF_LAST_STATUS, "");
        return "最近检查：" + when
                + (status.isEmpty() ? "" : " · " + status);
    }

    static void noteDiagnosis(Activity a, String status) {
        AppState.prefs(a).edit()
                .putLong(PREF_LAST_AT, System.currentTimeMillis())
                .putString(PREF_LAST_STATUS, status == null ? "" : status)
                .apply();
    }
    static final String PREF_URL = "ai_butler_url";
    static final String PREF_MODEL = "ai_butler_model";

    public static boolean enabled(Activity a) {
        return AppState.safeBoolean(a, PREF_ENABLED, false);
    }

    public static void show(Activity activity) {
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = UiKit.dp(activity, 20);
        root.setPadding(pad, UiKit.dp(activity, 8), pad,
                UiKit.dp(activity, 8));

        TextView intro = UiKit.label(activity,
                AiDiagCore.READ_ONLY_PROMISE
                + "没配 AI 也能用：下面的本地规则诊断不联网。",
                13.5f, false, UiKit.textMuted(activity));
        intro.setSingleLine(false);
        root.addView(intro);

        TextView whitelistTitle = UiKit.label(activity,
                "管家只看这些（白名单）", 14, true,
                UiKit.textPrimary(activity));
        whitelistTitle.setPadding(0, UiKit.dp(activity, 12), 0, 0);
        root.addView(whitelistTitle);
        StringBuilder wl = new StringBuilder();
        for (String item : AiDiagCore.READ_ONLY_WHITELIST) {
            wl.append("· ").append(item).append("\n");
        }
        TextView whitelist = UiKit.label(activity,
                wl.toString().trim(), 12.5f, false,
                UiKit.textMuted(activity));
        whitelist.setSingleLine(false);
        whitelist.setPadding(0, UiKit.dp(activity, 4), 0, 0);
        root.addView(whitelist);

        // ---- category chips ----
        TextView catTitle = UiKit.label(activity, "想查什么",
                14, true, UiKit.textPrimary(activity));
        catTitle.setPadding(0, UiKit.dp(activity, 14), 0, 0);
        root.addView(catTitle);
        final String[] category = {AiDiagCore.CAT_ALL};
        LinearLayout catBox = new LinearLayout(activity);
        catBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(catBox);
        java.util.List<Button> catBtns = new java.util.ArrayList<>();
        for (int row = 0; row < 2; row++) {
            LinearLayout line = UiKit.row(activity);
            int from = row * 4;
            int to = Math.min(from + 4, AiDiagCore.CATEGORIES.length);
            for (int i = from; i < to; i++) {
                final String cat = AiDiagCore.CATEGORIES[i];
                Button b = UiKit.smallButton(activity,
                        AiDiagCore.categoryLabel(cat));
                b.setSingleLine(false);
                b.setOnClickListener(v -> {
                    category[0] = cat;
                    for (Button other : catBtns) {
                        UiKit.setChipSelected(activity, other,
                                other == b);
                    }
                });
                catBtns.add(b);
                line.addView(b);
            }
            catBox.addView(line);
        }
        if (!catBtns.isEmpty()) {
            UiKit.setChipSelected(activity, catBtns.get(0), true);
        }

        TextView result = UiKit.label(activity,
                "选好类别，点「本地规则诊断」马上出结果；"
                + "配好自己的 AI 后可再点「AI 诊断」看补充分析。",
                13.5f, false, UiKit.textPrimary(activity));
        result.setSingleLine(false);
        result.setTextIsSelectable(true);
        result.setPadding(0, UiKit.dp(activity, 14), 0, 0);
        root.addView(result);

        LinearLayout diagRow = UiKit.row(activity);
        Button localBtn = UiKit.smallButton(activity, "本地规则诊断");
        localBtn.setSingleLine(false);
        Button aiBtn = UiKit.smallButton(activity, "AI 诊断");
        aiBtn.setSingleLine(false);
        Button copyBtn = UiKit.smallButton(activity, "复制诊断结果");
        copyBtn.setSingleLine(false);
        diagRow.addView(localBtn);
        diagRow.addView(aiBtn);
        diagRow.addView(copyBtn);
        root.addView(diagRow);
        copyBtn.setOnClickListener(v -> {
            if (!UiKit.copyText(activity, "AI管家诊断",
                    result.getText().toString())) {
                UiKit.toast(activity, "复制没成功，长按结果手动复制。");
            } else {
                UiKit.toast(activity, "诊断结果已复制。");
            }
        });

        // ---- user's own AI configuration (default off) ----
        TextView cfgTitle = UiKit.label(activity,
                "自己的 AI（可选，默认关）", 14, true,
                UiKit.textPrimary(activity));
        cfgTitle.setPadding(0, UiKit.dp(activity, 16), 0, 0);
        root.addView(cfgTitle);
        TextView cfgHint = UiKit.label(activity,
                "填你自己的 AI 服务（OpenAI 兼容接口）。"
                + "诊断时会把脱敏后的状态发到这个地址；"
                + "不填、不开都不影响网站、收款和外网。",
                12.5f, false, UiKit.textMuted(activity));
        cfgHint.setSingleLine(false);
        root.addView(cfgHint);

        Switch toggle = new Switch(activity);
        toggle.setText("开启 AI 诊断（只在点「AI 诊断」时联网）");
        toggle.setTextSize(14);
        toggle.setTextColor(UiKit.textPrimary(activity));
        toggle.setChecked(enabled(activity));
        toggle.setPadding(0, UiKit.dp(activity, 10), 0,
                UiKit.dp(activity, 4));
        UiKit.styleSwitch(activity, toggle);
        root.addView(toggle);
        toggle.setOnCheckedChangeListener((v, on) ->
                AppState.prefs(activity).edit()
                        .putBoolean(PREF_ENABLED, on).apply());

        EditText urlInput = input(activity,
                "API 地址，比如 https://服务商域名/v1",
                AppState.safeString(activity, PREF_URL, ""), false);
        root.addView(fieldLabel(activity, "API 地址"));
        root.addView(urlInput);
        EditText modelInput = input(activity,
                "模型名（服务商给的那个，可空）",
                AppState.safeString(activity, PREF_MODEL, ""), false);
        root.addView(fieldLabel(activity, "模型名"));
        root.addView(modelInput);
        boolean hasKey = SecureStore.has(activity,
                SecureStore.AI_BUTLER_KEY);
        EditText keyInput = input(activity,
                hasKey ? "密钥已保存（不显示，留空=不改）"
                        : "API 密钥（加密保存，不显示）",
                "", true);
        root.addView(fieldLabel(activity, "API 密钥"));
        root.addView(keyInput);

        TextView cfgStatus = UiKit.label(activity, hasKey
                ? "密钥已用手机 Keystore 加密保存，不会回显。"
                : "还没保存密钥。本机模型不需要密钥时可留空。",
                12.5f, false, UiKit.textMuted(activity));
        cfgStatus.setSingleLine(false);
        cfgStatus.setPadding(0, UiKit.dp(activity, 6), 0, 0);
        root.addView(cfgStatus);

        LinearLayout cfgRow = UiKit.row(activity);
        Button saveBtn = UiKit.smallButton(activity, "保存 AI 配置");
        saveBtn.setSingleLine(false);
        Button clearKeyBtn = UiKit.smallButton(activity, "清除密钥");
        clearKeyBtn.setSingleLine(false);
        cfgRow.addView(saveBtn);
        cfgRow.addView(clearKeyBtn);
        root.addView(cfgRow);

        saveBtn.setOnClickListener(v -> {
            String url = urlInput.getText().toString().trim();
            if (!url.isEmpty()) {
                String err = AiDiagCore.apiUrlError(url);
                if (!err.isEmpty()) {
                    UiKit.toast(activity, err);
                    return;
                }
            }
            String typedKey = keyInput.getText().toString().trim();
            if (!typedKey.isEmpty()
                    && !SecureStore.put(activity,
                            SecureStore.AI_BUTLER_KEY, typedKey)) {
                UiKit.toast(activity,
                        "密钥加密保存失败，没有存上，请重试。");
                return;
            }
            AppState.prefs(activity).edit()
                    .putString(PREF_URL, url)
                    .putString(PREF_MODEL,
                            modelInput.getText().toString().trim())
                    .apply();
            keyInput.setText("");
            boolean nowHas = SecureStore.has(activity,
                    SecureStore.AI_BUTLER_KEY);
            keyInput.setHint(nowHas
                    ? "密钥已保存（不显示，留空=不改）"
                    : "API 密钥（加密保存，不显示）");
            cfgStatus.setText(nowHas
                    ? "已保存。密钥用手机 Keystore 加密，不会回显。"
                    : "已保存地址和模型名（没填密钥）。");
            UiKit.toast(activity, "AI 配置已保存。");
        });
        clearKeyBtn.setOnClickListener(v -> {
            SecureStore.remove(activity, SecureStore.AI_BUTLER_KEY);
            keyInput.setText("");
            keyInput.setHint("API 密钥（加密保存，不显示）");
            cfgStatus.setText("密钥已清除。本地规则诊断不受影响。");
            UiKit.toast(activity, "密钥已清除。");
        });

        localBtn.setOnClickListener(v -> runDiagnosis(activity,
                category[0], false, result, localBtn, aiBtn));
        aiBtn.setOnClickListener(v -> runDiagnosis(activity,
                category[0], true, result, localBtn, aiBtn));

        ScrollView scroll = new ScrollView(activity);
        scroll.addView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        new AlertDialog.Builder(activity)
                .setTitle("AI 智能管家（只读诊断）")
                .setView(scroll)
                .setPositiveButton("完成", null)
                .show();
    }

    private static TextView fieldLabel(Activity a, String text) {
        TextView tv = UiKit.label(a, text, 13, false,
                UiKit.textMuted(a));
        tv.setPadding(0, UiKit.dp(a, 10), 0, UiKit.dp(a, 4));
        tv.setSingleLine(false);
        return tv;
    }

    private static EditText input(Activity a, String hint,
                                  String value, boolean password) {
        EditText et = new EditText(a);
        et.setHint(hint);
        if (value != null && !value.isEmpty()) et.setText(value);
        et.setSingleLine(true);
        if (password) {
            et.setInputType(InputType.TYPE_CLASS_TEXT
                    | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        } else {
            et.setInputType(InputType.TYPE_CLASS_TEXT
                    | InputType.TYPE_TEXT_VARIATION_URI);
        }
        UiKit.styleInput(a, et);
        return et;
    }

    private static boolean alive(Activity a) {
        return !a.isDestroyed() && !a.isFinishing();
    }

    private static void runDiagnosis(Activity activity, String cat,
                                     boolean useAi, TextView result,
                                     Button localBtn, Button aiBtn) {
        localBtn.setEnabled(false);
        aiBtn.setEnabled(false);
        result.setText(useAi
                ? "正在看真实状态，先出本地诊断，再问你的 AI…"
                : "正在看真实状态…");
        Handler handler = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            String local;
            AiDiagCore.Snapshot snapshot = null;
            try {
                snapshot = collect(activity);
                local = AiDiagCore.localReport(snapshot, cat);
            } catch (Throwable e) {
                local = "本地诊断没跑完（已拦下，不影响网站运行）。"
                        + "关掉再打开试一次；还不行看监控→监控记录。";
            }
            final String localText = local;
            final AiDiagCore.Snapshot snap = snapshot;
            handler.post(() -> {
                if (!alive(activity)) return;
                result.setText(localText);
                noteDiagnosis(activity, useAi
                        ? "本地检查完成，AI 补充中" : "本地检查完成");
                if (!useAi) {
                    localBtn.setEnabled(true);
                    aiBtn.setEnabled(true);
                }
            });
            if (!useAi) return;
            String aiText;
            try {
                aiText = askAi(activity, snap, cat);
            } catch (Throwable e) {
                aiText = "AI 这次没用上（已拦下）。上面的本地诊断"
                        + "照样有效，网站、收款和外网不受影响。";
            }
            final String shown = localText + "\n\n—— AI 补充 ——\n"
                    + aiText;
            handler.post(() -> {
                if (!alive(activity)) return;
                result.setText(shown);
                noteDiagnosis(activity, "本地 + AI 检查完成");
                localBtn.setEnabled(true);
                aiBtn.setEnabled(true);
            });
        }, "ai-butler-diag").start();
    }

    /**
     * Whitelist snapshot from real state. Presence-only secret
     * checks; no site name, domain, URL, amount or secret value
     * is ever put into the snapshot.
     */
    static AiDiagCore.Snapshot collect(Activity activity) {
        AiDiagCore.Snapshot s = new AiDiagCore.Snapshot();
        try {
            s.appVersion = activity.getPackageManager()
                    .getPackageInfo(activity.getPackageName(), 0)
                    .versionName;
        } catch (Exception ignored) { }
        SiteStore store = new SiteStore(activity.getFilesDir(),
                AppState.phpRuntimeAvailable(activity),
                AppState.javaRuntimeAvailable(activity));
        SiteStore.Site site = store.loadSite(
                AppState.currentSiteId(activity));
        s.hasSite = site != null;
        if (site != null) {
            s.siteType = site.type == null ? "UNKNOWN" : site.type;
            try {
                SiteConfig cfg = SiteConfig.load(
                        store.siteDirOf(site));
                s.phpVersion = cfg.phpVersion;
                s.corsEnabled = cfg.cors;
                s.legacyCompat = cfg.legacyCompat;
                s.accessPasswordSet = cfg.useSitePassword
                        && SecureStore.has(activity,
                                SecureStore.sitePasswordKey(site.id));
            } catch (Throwable ignored) { }
            try {
                List<DbCore.DbFile> dbs = DbCore.preferLiveDatabases(
                        DbCore.discover(store.siteDirOf(site),
                                site.filesDir, site.dataDir));
                if (!dbs.isEmpty()) s.dbKind = "sqlite";
            } catch (Throwable ignored) { }
        }
        s.serverRunning = ServerService.isRunning();
        s.tunnelState = ServerService.tunnelState().name();
        s.tunnelProvider = ServerService.tunnelProviderLabel();
        s.tunnelVisitorScreen = ServerService.tunnelVisitorScreen();
        s.tunnelLatencyMs = ServerService.tunnelLatencyMs();
        s.fixedDomainConfigured = FreeDomainSync.configured(activity);
        if (!s.accessPasswordSet) {
            s.accessPasswordSet = SecureStore.has(activity,
                    SecureStore.GLOBAL_PASSWORD)
                    || AppState.prefs(activity).contains("password");
        }
        s.mariaRunning = V2Manager.mariaRunning();
        try {
            s.mariaInitialized = V2Manager.mariaInitialized(activity);
        } catch (Throwable ignored) { }
        if ("unknown".equals(s.dbKind) && s.mariaInitialized) {
            s.dbKind = "mysql";
        }
        s.payEnabled = PayWatch.enabled(activity);
        s.payListenerConnected = PayWatch.listenerConnected();
        s.payNotificationAccess =
                PayWatch.notificationAccessGranted(activity);
        s.payBoundSiteMissing = PayWatch.boundSiteMissing(activity);
        PayOutboxCore.Stats stats = PayWatch.payStats(activity);
        s.payWaiting = stats.waiting;
        s.payManual = stats.manual;
        s.payFailed = stats.failed;
        s.payTodayConfirmed = PayWatch.todaySummary(activity).count;
        try {
            android.os.StatFs fs = new android.os.StatFs(
                    activity.getFilesDir().getAbsolutePath());
            s.storageFreeMb = fs.getAvailableBytes() / (1024 * 1024);
        } catch (Throwable ignored) { }
        List<String> history = HistoryLog.readLines(activity,
                HistoryCore.MAX_LINES);
        long since = System.currentTimeMillis() - 24L * 3600_000L;
        s.historyVisits24h = (int) HistoryCore.countSince(history,
                HistoryCore.VISIT, since);
        s.historyPay24h = (int) HistoryCore.countSince(history,
                HistoryCore.PAY, since);
        s.historyChannel24h = (int) HistoryCore.countSince(history,
                HistoryCore.CHANNEL, since);
        s.historyProbeFail24h = (int) HistoryCore.countSince(history,
                HistoryCore.PROBE, since);
        s.historyBackup24h = (int) HistoryCore.countSince(history,
                HistoryCore.BACKUP, since);
        s.historyAnomaly24h = (int) HistoryCore.countSince(history,
                HistoryCore.ANOMALY, since);
        s.recentEvents.addAll(HistoryLog.displayLines(activity, 30));
        s.recentLogs.addAll(AppState.readLogLines(activity, 80));
        return s;
    }

    /** Ask the user's own endpoint; plain-Chinese failure text. */
    static String askAi(Activity activity,
                                AiDiagCore.Snapshot snapshot,
                                String cat) {
        if (snapshot == null) {
            return "状态没读全，这次没问 AI。本地诊断在上面。";
        }
        if (!enabled(activity)) {
            return "AI 诊断还没开启（默认关）。在下面打开开关、"
                    + "填自己的 API 地址再点一次；"
                    + "不开启也不影响本地诊断和网站运行。";
        }
        int budget = AppState.safeInt(activity,
                AiButler2Ui.PREF_BUDGET, 0);
        int used = AppState.safeInt(activity, AiButler2Ui.PREF_USED, 0);
        if (com.phoneserver.app.core.AiButler2Core
                .budgetExceeded(used, budget)) {
            return "AI 调用已达到你设的预算（" + budget
                    + " 次），这次没联网。本地诊断在上面；"
                    + "可在 AI 工作空间运维设置里调整预算。";
        }
        String rawUrl = AppState.safeString(activity, PREF_URL, "");
        String urlErr = AiDiagCore.apiUrlError(rawUrl);
        if (!urlErr.isEmpty()) {
            return urlErr + "本地诊断在上面，网站不受影响。";
        }
        String url = AiDiagCore.normalizeApiUrl(rawUrl);
        String model = AppState.safeString(activity, PREF_MODEL, "");
        // Only the butler's own key is read, only for this call.
        String key = SecureStore.get(activity,
                SecureStore.AI_BUTLER_KEY);
        String body = AiDiagCore.buildRequestJson(model,
                AiDiagCore.buildPrompt(snapshot, cat));
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(30000);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            // Never follow a redirect with the user's key attached.
            conn.setInstanceFollowRedirects(false);
            conn.setRequestProperty("Content-Type",
                    "application/json; charset=utf-8");
            if (key != null && !key.isEmpty()) {
                conn.setRequestProperty("Authorization",
                        "Bearer " + key);
            }
            AppState.prefs(activity).edit().putInt(
                    AiButler2Ui.PREF_USED, used + 1).apply();
            byte[] payload = body.getBytes(StandardCharsets.UTF_8);
            try (OutputStream out = conn.getOutputStream()) {
                out.write(payload);
            }
            int code = conn.getResponseCode();
            String response = readCapped(code >= 200 && code < 300
                    ? conn.getInputStream() : conn.getErrorStream());
            if (code < 200 || code >= 300) {
                return aiHttpError(code)
                        + "本地诊断在上面，网站、收款和外网不受影响。";
            }
            String text = AiDiagCore.parseResponse(response);
            if (text.isEmpty()) {
                return "AI 返回了看不懂的内容（接口可能不是 "
                        + "OpenAI 兼容格式）。本地诊断在上面，"
                        + "网站不受影响。";
            }
            return text + "\n\n（AI 只给了建议，没有执行任何操作；"
                    + "动手前请按步骤自己确认。）";
        } catch (SocketTimeoutException e) {
            return "AI 接口超时没回复。本地诊断在上面，"
                    + "网站、收款和外网不受影响；"
                    + "换个网络或稍后再点一次。";
        } catch (Exception e) {
            return "连不上你填的 AI 地址。检查地址、网络和 VPN；"
                    + "本地诊断在上面，网站不受影响。";
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String aiHttpError(int code) {
        if (code == 401 || code == 403) {
            return "AI 接口拒绝了（" + code
                    + "）：多半是密钥不对或没权限，重新保存一次密钥。";
        }
        if (code == 404) {
            return "AI 接口找不到（404）：检查 API 地址和模型名。";
        }
        if (code == 429) {
            return "AI 接口限流/额度不足（429）：等一会儿或查服务商额度。";
        }
        if (code >= 300 && code < 400) {
            return "AI 地址在跳转（" + code
                    + "），为保护密钥没有跟过去；填跳转后的最终地址。";
        }
        return "AI 接口返回错误（" + code + "）。";
    }

    private static String readCapped(InputStream in) throws Exception {
        if (in == null) return "";
        try (InputStream stream = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = stream.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > 256 * 1024) break;
            }
            return out.toString(StandardCharsets.UTF_8.name());
        }
    }
}
