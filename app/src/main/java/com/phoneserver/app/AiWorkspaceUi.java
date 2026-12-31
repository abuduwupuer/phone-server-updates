package com.phoneserver.app;

import android.app.Activity;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

import com.phoneserver.app.core.AiDiagCore;
import com.phoneserver.app.core.AiWorkspaceCore;
import com.phoneserver.app.core.CapabilityCore;
import com.phoneserver.app.core.UiPalette;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * v4.1 stage 2: AI workspace — an independent page (not a
 * dialog): conversation area, quick diagnosis chips
 * （全面体检/网站/PHP/数据库/隧道/安全）, result cards with
 * risk level + steps, diagnosis history, and the user's own AI
 * service configuration.
 *
 * Safety (unchanged from v4.0): local rules work offline; the
 * user's AI is default-off with the key in Keystore; only the
 * whitelisted sanitized snapshot may be sent; the assistant
 * only gives steps — no shell, no high-risk actions, no
 * secrets. If AI is unavailable everything else keeps working.
 */
public final class AiWorkspaceUi {

    private final Activity activity;
    private final Runnable onBack;
    private final Runnable onAutoShop;
    private LinearLayout chatBox;
    private LinearLayout resultBox;
    private LinearLayout historyBox;
    private EditText questionInput;
    private boolean busy;

    static final String PREF_HISTORY = "ai_workspace_history";

    public AiWorkspaceUi(Activity activity, Runnable onBack) {
        this(activity, onBack, null);
    }

    public AiWorkspaceUi(Activity activity, Runnable onBack,
                         Runnable onAutoShop) {
        this.activity = activity;
        this.onBack = onBack;
        this.onAutoShop = onAutoShop;
    }

    private int dp(int v) { return UiKit.dp(activity, v); }

    public void build(LinearLayout root) {
        LinearLayout head = UiKit.card(activity, root, "AI 管家");
        TextView intro = UiKit.label(activity,
                "部署、检查、修复。危险操作先确认。"
                        + AiWorkspaceCore.SCOPE_TEXT,
                UiPalette.TEXT_AUX, false, UiKit.textMuted(activity));
        intro.setSingleLine(false);
        intro.setPadding(0, dp(8), 0, 0);
        head.addView(intro);
        TextView last = UiKit.label(activity,
                AiButlerUi.lastDiagnosisLine(activity), 13, false,
                UiKit.textMuted(activity));
        last.setSingleLine(false);
        last.setPadding(0, dp(6), 0, 0);
        head.addView(last);
        Button back = UiKit.smallButton(activity, "返回工作台");
        back.setOnClickListener(v -> onBack.run());
        head.addView(back);

        // ---- v4.2.9 one-tap auto shop (acts only on tap) ----
        if (onAutoShop != null) {
            LinearLayout auto = UiKit.card(activity, root,
                    com.phoneserver.app.core.AutoShopCore.TITLE);
            TextView autoIntro = UiKit.label(activity,
                    com.phoneserver.app.core.AutoShopCore.INTRO,
                    13.5f, false, UiKit.textMuted(activity));
            autoIntro.setSingleLine(false);
            autoIntro.setPadding(0, dp(8), 0, 0);
            auto.addView(autoIntro);
            Button autoBtn = UiKit.bigButton(activity,
                    com.phoneserver.app.core.AutoShopCore.ENTRY_LABEL,
                    Color.parseColor("#00897B"));
            autoBtn.setSingleLine(false);
            autoBtn.setOnClickListener(v -> onAutoShop.run());
            auto.addView(autoBtn);
        }

        // ---- V5.0 AI Butler 2.0 ----
        new AiButler2Ui(activity, onAutoShop).build(root);

        // ---- quick diagnosis ----
        LinearLayout quick = UiKit.card(activity, root, "快捷操作");
        for (int row = 0; row < 2; row++) {
            LinearLayout line = UiKit.row(activity);
            int from = row * 4;
            int to = Math.min(from + 4,
                    AiWorkspaceCore.QUICK_LABELS.length);
            for (int i = from; i < to; i++) {
                final int index = i;
                Button b = UiKit.smallButton(activity,
                        AiWorkspaceCore.QUICK_LABELS[i]);
                b.setSingleLine(false);
                b.setOnClickListener(v -> diagnose(
                        AiWorkspaceCore.quickCategory(index),
                        AiWorkspaceCore.QUICK_LABELS[index], false));
                line.addView(b);
            }
            quick.addView(line);
        }
        LinearLayout aiRow = UiKit.row(activity);
        Button aiBtn = UiKit.smallButton(activity,
                "全面体检 + AI 补充");
        aiBtn.setSingleLine(false);
        aiBtn.setOnClickListener(v -> diagnose(
                AiDiagCore.CAT_ALL, "全面体检", true));
        Button reportBtn = UiKit.smallButton(activity,
                "生成安全体检报告");
        reportBtn.setSingleLine(false);
        reportBtn.setOnClickListener(v -> securityReport());
        aiRow.addView(aiBtn);
        aiRow.addView(reportBtn);
        quick.addView(aiRow);
        UiKit.help(activity, quick, "ai-workspace-quick",
                "按真实状态检查。");

        // ---- result cards ----
        LinearLayout resultCard = UiKit.card(activity, root,
                "诊断结果");
        resultBox = new LinearLayout(activity);
        resultBox.setOrientation(LinearLayout.VERTICAL);
        resultCard.addView(resultBox);
        showResultPlaceholder();

        // ---- conversation ----
        LinearLayout chatCard = UiKit.card(activity, root, "对话（本地诊断）");
        chatBox = new LinearLayout(activity);
        chatBox.setOrientation(LinearLayout.VERTICAL);
        chatCard.addView(chatBox);
        addBubble(false, "说网站/PHP/数据库/外网/安全/MPay 的问题，"
                + "或点快捷操作。闲聊我答不了。");
        questionInput = new EditText(activity);
        questionInput.setHint("问诊断问题，如：网站为什么打不开");
        questionInput.setSingleLine(false);
        questionInput.setMinLines(1);
        questionInput.setMaxLines(3);
        UiKit.styleInput(activity, questionInput);
        LinearLayout.LayoutParams inputLp =
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
        inputLp.topMargin = dp(10);
        questionInput.setLayoutParams(inputLp);
        chatCard.addView(questionInput);
        LinearLayout sendRow = UiKit.row(activity);
        Button sendBtn = UiKit.smallButton(activity, "发送并诊断");
        sendBtn.setSingleLine(false);
        sendBtn.setOnClickListener(v -> ask());
        Button clearBtn = UiKit.smallButton(activity, "清空对话");
        clearBtn.setSingleLine(false);
        clearBtn.setOnClickListener(v -> {
            chatBox.removeAllViews();
            addBubble(false, "已清空。");
        });
        sendRow.addView(sendBtn);
        sendRow.addView(clearBtn);
        chatCard.addView(sendRow);

        // ---- history ----
        LinearLayout historyCard = UiKit.card(activity, root,
                "历史");
        historyBox = new LinearLayout(activity);
        historyBox.setOrientation(LinearLayout.VERTICAL);
        historyCard.addView(historyBox);
        refreshHistory();

        // ---- AI service configuration ----
        buildConfig(root);
    }

    private void showResultPlaceholder() {
        resultBox.removeAllViews();
        TextView tv = UiKit.label(activity,
                "暂无结果。",
                14, false, UiKit.textMuted(activity));
        tv.setSingleLine(false);
        tv.setPadding(0, dp(8), 0, 0);
        resultBox.addView(tv);
    }

    private void addBubble(boolean mine, String text) {
        TextView tv = UiKit.label(activity, text, 14, false,
                mine ? Color.WHITE : UiKit.textPrimary(activity));
        tv.setSingleLine(false);
        tv.setTextIsSelectable(true);
        tv.setPadding(dp(12), dp(10), dp(12), dp(10));
        tv.setBackground(mine
                ? UiKit.gradient(UiKit.accentGradient(activity), dp(16))
                : UiKit.glass(activity, 16));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        lp.gravity = mine ? Gravity.END : Gravity.START;
        tv.setLayoutParams(lp);
        chatBox.addView(tv);
    }

    private void ask() {
        String q = questionInput.getText().toString().trim();
        if (q.isEmpty()) {
            UiKit.toast(activity, "先输入问题，或点快捷诊断。");
            return;
        }
        questionInput.setText("");
        addBubble(true, AiWorkspaceCore.sanitizeQuestion(q));
        if (q.contains("部署") || q.contains("建站") || q.contains("开店")) {
            addBubble(false, "可以。先点上方「分析当前源码」看报告，"
                    + "再点「查看部署计划」确认范围，最后「授权并执行计划」。"
                    + "没有网站时点一键自动上线上传源码 zip。");
            return;
        }
        if (AiWorkspaceCore.isPaymentQuestion(q)) {
            addBubble(false, AiWorkspaceCore.PAYMENT_GUIDANCE_TEXT);
            return;
        }
        if (!AiWorkspaceCore.isKnownTopic(q)) {
            addBubble(false, AiWorkspaceCore.UNKNOWN_TOPIC_TEXT);
            return;
        }
        if (AiWorkspaceCore.asksToExecute(q)) {
            addBubble(false, AiWorkspaceCore.REFUSAL_TEXT);
            return;
        }
        String cat = AiWorkspaceCore.categoryForQuestion(q);
        diagnose(cat, AiDiagCore.categoryLabel(cat), false);
    }

    private void diagnose(String category, String label,
                          boolean useAi) {
        if (busy) {
            UiKit.toast(activity, "正在诊断，稍等一下。");
            return;
        }
        busy = true;
        addBubble(false, "正在看真实状态（" + label + "）…");
        Handler handler = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            AiDiagCore.Snapshot snapshot = null;
            List<AiDiagCore.Finding> findings = null;
            String error = "";
            try {
                snapshot = AiButlerUi.collect(activity);
                findings = AiDiagCore.localFindings(snapshot,
                        category);
            } catch (Throwable e) {
                error = "本地诊断没跑完（已拦下，不影响网站运行）。"
                        + "再点一次试试，还不行看监控→监控记录。";
            }
            final List<AiDiagCore.Finding> shown = findings;
            final AiDiagCore.Snapshot snap = snapshot;
            final String err = error;
            handler.post(() -> {
                if (!alive()) { busy = false; return; }
                if (shown == null) {
                    addBubble(false, err);
                    busy = false;
                    return;
                }
                renderFindings(label, shown);
                String risk = AiWorkspaceCore.riskLevel(shown);
                addBubble(false, label + "完成：风险等级「" + risk
                        + "」。 " + AiWorkspaceCore.riskSummary(risk)
                        + "详情在上面的诊断结果卡。");
                noteHistory(category, risk, shown, useAi);
                AiButlerUi.noteDiagnosis(activity,
                        label + " · 风险" + risk);
                if (!useAi) busy = false;
            });
            if (!useAi || snap == null) {
                if (useAi && snap == null) busy = false;
                return;
            }
            String aiText;
            try {
                aiText = AiButlerUi.askAi(activity, snap, category);
            } catch (Throwable e) {
                aiText = "AI 这次没用上（已拦下）。本地诊断照样有效，"
                        + "网站和外网不受影响。";
            }
            final String shownAi = aiText;
            handler.post(() -> {
                busy = false;
                if (!alive()) return;
                addBubble(false, "AI 补充：\n" + shownAi);
            });
        }, "ai-workspace-diag").start();
    }

    private void renderFindings(String label,
                                List<AiDiagCore.Finding> findings) {
        resultBox.removeAllViews();
        String risk = AiWorkspaceCore.riskLevel(findings);
        TextView head = UiKit.label(activity,
                label + " · 风险等级：" + risk + "\n"
                        + AiWorkspaceCore.riskSummary(risk)
                        + "\n高 " + AiWorkspaceCore.countSeverity(
                                findings, "高")
                        + " 项 · 中 " + AiWorkspaceCore.countSeverity(
                                findings, "中")
                        + " 项 · 低 " + AiWorkspaceCore.countSeverity(
                                findings, "低")
                        + " 项 · 正常 " + AiWorkspaceCore
                                .countSeverity(findings, "正常")
                        + " 项",
                15, true, riskColor(risk));
        head.setSingleLine(false);
        head.setPadding(0, dp(8), 0, 0);
        resultBox.addView(head);
        for (AiDiagCore.Finding f : findings) {
            LinearLayout item = new LinearLayout(activity);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setPadding(dp(12), dp(10), dp(12), dp(10));
            item.setBackground(UiKit.glass(activity, 14));
            LinearLayout.LayoutParams lp =
                    new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(8);
            item.setLayoutParams(lp);
            TextView title = UiKit.label(activity,
                    "[" + f.severity + "] " + f.title, 14.5f, true,
                    riskColor(f.severity));
            title.setSingleLine(false);
            item.addView(title);
            TextView body = UiKit.label(activity,
                    "依据：" + f.evidence + "\n操作建议：" + f.steps,
                    13.5f, false, UiKit.textPrimary(activity));
            body.setSingleLine(false);
            body.setTextIsSelectable(true);
            body.setPadding(0, dp(4), 0, 0);
            item.addView(body);
            resultBox.addView(item);
        }
        Button copy = UiKit.smallButton(activity, "复制诊断结果");
        copy.setSingleLine(false);
        copy.setOnClickListener(v -> {
            StringBuilder sb = new StringBuilder(label)
                    .append(" · 风险等级：").append(risk).append('\n');
            for (AiDiagCore.Finding f : findings) {
                sb.append('[').append(f.severity).append("] ")
                        .append(f.title).append("\n依据：")
                        .append(f.evidence).append("\n操作建议：")
                        .append(f.steps).append('\n');
            }
            UiKit.toast(activity, UiKit.copyText(activity,
                    "AI诊断结果", sb.toString())
                    ? "诊断结果已复制。" : "复制没成功，长按文字手动复制。");
        });
        resultBox.addView(copy);
    }

    private int riskColor(String risk) {
        if ("高".equals(risk)) return UiKit.danger(activity);
        if ("中".equals(risk)) return UiKit.warning(activity);
        if ("低".equals(risk)) return UiKit.accent(activity);
        return UiKit.success(activity);
    }

    private void securityReport() {
        if (busy) {
            UiKit.toast(activity, "正在诊断，稍等一下。");
            return;
        }
        busy = true;
        Handler handler = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            String report;
            try {
                AiDiagCore.Snapshot snap = AiButlerUi.collect(
                        activity);
                report = CapabilityCore.securityReport(
                        AiDiagCore.localFindings(snap,
                                AiDiagCore.CAT_ALL),
                        System.currentTimeMillis());
            } catch (Throwable e) {
                report = "安全体检没跑完（已拦下，不影响网站）。"
                        + "再点一次试试。";
            }
            final String shown = report;
            handler.post(() -> {
                busy = false;
                if (!alive()) return;
                addBubble(false, shown);
                new android.app.AlertDialog.Builder(activity)
                        .setTitle("一键安全体检报告")
                        .setMessage(shown)
                        .setPositiveButton("复制报告", (d, w) ->
                                UiKit.toast(activity, UiKit.copyText(
                                        activity, "安全体检报告", shown)
                                        ? "报告已复制。"
                                        : "复制没成功，长按文字手动复制。"))
                        .setNegativeButton("关闭", null)
                        .show();
            });
        }, "ai-security-report").start();
    }

    private void noteHistory(String category, String risk,
                             List<AiDiagCore.Finding> findings,
                             boolean aiUsed) {
        AiWorkspaceCore.HistoryEntry e =
                new AiWorkspaceCore.HistoryEntry();
        e.atMs = System.currentTimeMillis();
        e.category = category;
        e.risk = risk;
        e.aiUsed = aiUsed;
        e.title = findings == null || findings.isEmpty() ? ""
                : findings.get(0).title;
        List<AiWorkspaceCore.HistoryEntry> all =
                AiWorkspaceCore.addHistory(
                        AiWorkspaceCore.decodeHistory(
                                AppState.safeString(activity,
                                        PREF_HISTORY, "")), e);
        AppState.prefs(activity).edit().putString(PREF_HISTORY,
                AiWorkspaceCore.encodeHistory(all)).apply();
        refreshHistory();
    }

    private void refreshHistory() {
        if (historyBox == null) return;
        historyBox.removeAllViews();
        List<AiWorkspaceCore.HistoryEntry> all =
                AiWorkspaceCore.decodeHistory(AppState.safeString(
                        activity, PREF_HISTORY, ""));
        if (all.isEmpty()) {
            TextView tv = UiKit.label(activity,
                    "还没有历史诊断。跑一次快捷诊断就会记在这里。",
                    13.5f, false, UiKit.textMuted(activity));
            tv.setSingleLine(false);
            tv.setPadding(0, dp(8), 0, 0);
            historyBox.addView(tv);
            return;
        }
        SimpleDateFormat fmt = new SimpleDateFormat("MM-dd HH:mm",
                Locale.ROOT);
        for (AiWorkspaceCore.HistoryEntry e : all) {
            TextView tv = UiKit.label(activity,
                    fmt.format(new Date(e.atMs)) + " · "
                            + AiDiagCore.categoryLabel(e.category)
                            + " · 风险" + e.risk
                            + (e.aiUsed ? " · 含AI补充" : "")
                            + (e.title.isEmpty() ? ""
                                    : "\n" + e.title),
                    13.5f, false, UiKit.textPrimary(activity));
            tv.setSingleLine(false);
            tv.setPadding(0, dp(8), 0, 0);
            historyBox.addView(tv);
        }
        Button clear = UiKit.smallButton(activity, "清空历史诊断");
        clear.setSingleLine(false);
        clear.setOnClickListener(v -> {
            AppState.prefs(activity).edit()
                    .remove(PREF_HISTORY).apply();
            refreshHistory();
            UiKit.toast(activity, "历史诊断已清空。");
        });
        historyBox.addView(clear);
    }

    // ---- AI service configuration (default off) -------------------

    private void buildConfig(LinearLayout root) {
        LinearLayout card = UiKit.card(activity, root,
                "AI 服务配置（可选，默认关）");
        TextView hint = UiKit.label(activity,
                "填你自己的 AI 服务（OpenAI 兼容接口）。只在点"
                        + "「全面体检 + AI 补充」时联网，发送白名单"
                        + "脱敏状态；不填、不开都不影响网站和外网。"
                        + "密钥用手机 Keystore 加密保存，点输入框右眼可显示。",
                12.5f, false, UiKit.textMuted(activity));
        hint.setSingleLine(false);
        hint.setPadding(0, dp(8), 0, 0);
        card.addView(hint);

        Switch toggle = new Switch(activity);
        toggle.setText("开启 AI 诊断（只在点 AI 补充时联网）");
        toggle.setTextSize(14);
        toggle.setTextColor(UiKit.textPrimary(activity));
        toggle.setChecked(AiButlerUi.enabled(activity));
        toggle.setPadding(0, dp(10), 0, dp(4));
        UiKit.styleSwitch(activity, toggle);
        card.addView(toggle);
        toggle.setOnCheckedChangeListener((v, on) ->
                AppState.prefs(activity).edit().putBoolean(
                        AiButlerUi.PREF_ENABLED, on).apply());

        EditText urlInput = input(
                "API 地址，比如 https://服务商域名/v1",
                AppState.safeString(activity,
                        AiButlerUi.PREF_URL, ""), false);
        card.addView(fieldLabel("API 地址"));
        card.addView(urlInput);
        EditText modelInput = input("模型名（服务商给的那个，可空）",
                AppState.safeString(activity,
                        AiButlerUi.PREF_MODEL, ""), false);
        card.addView(fieldLabel("模型名"));
        card.addView(modelInput);
        boolean hasKey = SecureStore.has(activity,
                SecureStore.AI_BUTLER_KEY);
        EditText keyInput = input(hasKey
                        ? "密钥已保存（点右眼显示，留空=不改）"
                        : "API 密钥（加密保存）", "", true);
        card.addView(fieldLabel("API 密钥"));
        card.addView(keyInput);
        TextView status = UiKit.label(activity, hasKey
                        ? "密钥已用手机 Keystore 加密保存，不会回显。"
                        : "还没保存密钥。本机模型不需要密钥时可留空。",
                12.5f, false, UiKit.textMuted(activity));
        status.setSingleLine(false);
        status.setPadding(0, dp(6), 0, 0);
        card.addView(status);

        LinearLayout row = UiKit.row(activity);
        Button save = UiKit.smallButton(activity, "保存 AI 配置");
        save.setSingleLine(false);
        Button clearKey = UiKit.smallButton(activity, "清除密钥");
        clearKey.setSingleLine(false);
        row.addView(save);
        row.addView(clearKey);
        card.addView(row);
        save.setOnClickListener(v -> {
            String url = urlInput.getText().toString().trim();
            if (!url.isEmpty()) {
                String err = AiDiagCore.apiUrlError(url);
                if (!err.isEmpty()) {
                    UiKit.toast(activity, err);
                    return;
                }
            }
            String typedKey = keyInput.getText().toString().trim();
            if (!typedKey.isEmpty() && !SecureStore.put(activity,
                    SecureStore.AI_BUTLER_KEY, typedKey)) {
                UiKit.toast(activity,
                        "密钥加密保存失败，没有存上，请重试。");
                return;
            }
            AppState.prefs(activity).edit()
                    .putString(AiButlerUi.PREF_URL, url)
                    .putString(AiButlerUi.PREF_MODEL,
                            modelInput.getText().toString().trim())
                    .apply();
            keyInput.setText("");
            boolean nowHas = SecureStore.has(activity,
                    SecureStore.AI_BUTLER_KEY);
            keyInput.setHint(nowHas
                    ? "密钥已保存（点右眼显示，留空=不改）"
                    : "API 密钥（加密保存）");
            status.setText(nowHas
                    ? "已保存。密钥用手机 Keystore 加密，不会回显。"
                    : "已保存地址和模型名（没填密钥）。");
            UiKit.toast(activity, "AI 配置已保存。");
        });
        clearKey.setOnClickListener(v -> {
            SecureStore.remove(activity,
                    SecureStore.AI_BUTLER_KEY);
            keyInput.setText("");
            keyInput.setHint("API 密钥（加密保存）");
            status.setText("密钥已清除。本地规则诊断不受影响。");
            UiKit.toast(activity, "密钥已清除。");
        });

        TextView wlTitle = UiKit.label(activity,
                "管家只看这些（白名单）", 14, true,
                UiKit.textPrimary(activity));
        wlTitle.setPadding(0, dp(14), 0, 0);
        card.addView(wlTitle);
        StringBuilder wl = new StringBuilder();
        for (String item : AiDiagCore.READ_ONLY_WHITELIST) {
            wl.append("· ").append(item).append('\n');
        }
        TextView whitelist = UiKit.label(activity,
                wl.toString().trim(), 12.5f, false,
                UiKit.textMuted(activity));
        whitelist.setSingleLine(false);
        whitelist.setPadding(0, dp(4), 0, 0);
        card.addView(whitelist);
    }

    private TextView fieldLabel(String text) {
        TextView tv = UiKit.label(activity, text, 13, false,
                UiKit.textMuted(activity));
        tv.setPadding(0, dp(10), 0, dp(4));
        tv.setSingleLine(false);
        return tv;
    }

    private EditText input(String hint, String value,
                           boolean password) {
        EditText et = new EditText(activity);
        et.setHint(hint);
        if (value != null && !value.isEmpty()) et.setText(value);
        et.setSingleLine(true);
        et.setInputType(InputType.TYPE_CLASS_TEXT | (password
                ? InputType.TYPE_TEXT_VARIATION_PASSWORD
                : InputType.TYPE_TEXT_VARIATION_URI));
        UiKit.styleInput(activity, et);
        if (password) UiKit.addSecretEye(activity, et,
                () -> SecureStore.get(activity, SecureStore.AI_BUTLER_KEY));
        return et;
    }

    private boolean alive() {
        return !activity.isDestroyed() && !activity.isFinishing();
    }
}
