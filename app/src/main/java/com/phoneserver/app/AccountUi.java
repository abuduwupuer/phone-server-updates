package com.phoneserver.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.phoneserver.app.core.AccountCore;
import com.phoneserver.app.core.FingerprintCore;

/**
 * v2.9.1 optional app-lock unlock page (v2.9.0 forced login was
 * removed: a single-device account cannot sync to a new phone).
 * Only shown when the user turned the app lock on in 我的.
 * Overlay only: website/notifications/payment keep running.
 */
public final class AccountUi {

    public interface Done {
        void onLoggedIn();
    }

    private final Activity activity;
    private final Done done;
    private FrameLayout overlay;
    private LinearLayout formBox;
    private TextView errorText;
        private String selectedQuestion = AccountCore.RECOVERY_QUESTIONS[0];
    private Button questionBtn;

    public AccountUi(Activity activity, Done done) {
        this.activity = activity;
        this.done = done;
    }

    private int dp(int v) { return UiKit.dp(activity, v); }

    /** Build the overlay; caller adds it over the whole window. */
    public View build() {
        overlay = new FrameLayout(activity);
        overlay.setClickable(true);
        overlay.setFocusable(true);
        overlay.addView(UiKit.backgroundView(activity));

        ScrollView scroll = new ScrollView(activity);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(24), dp(48), dp(24), dp(32));
        scroll.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        overlay.addView(scroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        overlay.setOnApplyWindowInsetsListener((v, insets) -> {
            int bottom = Math.max(insets.getStableInsetBottom(),
                    insets.getSystemWindowInsetBottom());
            v.setPadding(insets.getStableInsetLeft(),
                    insets.getStableInsetTop(),
                    insets.getStableInsetRight(), bottom);
            return insets;
        });
        overlay.requestApplyInsets();

        // Aurora logo tile, same as header / launcher icon.
        LinearLayout logo = new LinearLayout(activity);
        logo.setGravity(Gravity.CENTER);
        android.graphics.drawable.GradientDrawable logoBg =
                new android.graphics.drawable.GradientDrawable(
                        android.graphics.drawable.GradientDrawable
                                .Orientation.TL_BR,
                        new int[]{0xFF5B4BD6, 0xFF2E6BF0, 0xFF0FB5C9});
        logoBg.setCornerRadius(dp(16));
        logo.setBackground(logoBg);
        LinearLayout.LayoutParams logoLp = new LinearLayout.LayoutParams(
                dp(64), dp(64));
        logoLp.gravity = Gravity.CENTER_HORIZONTAL;
        logo.setLayoutParams(logoLp);
        logo.addView(UiKit.icon(activity, UiKit.ICON_PHONE_SERVER, 40,
                Color.WHITE));
        root.addView(logo);

        TextView title = UiKit.label(activity, "手机服务器", 20, true,
                UiKit.textPrimary(activity));
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, dp(14), 0, 0);
        root.addView(title);

        boolean fp = FingerprintCore.shouldPrompt(
                AccountManager.appLockEnabled(activity),
                AccountManager.fingerprintEnabled(activity),
                BiometricLock.capability(activity));
        TextView sub = UiKit.label(activity,
                fp ? "按指纹解锁，或输应用锁密码"
                        : "应用锁已开启，输密码解锁",
                13.5f, false, UiKit.textMuted(activity));
        sub.setGravity(Gravity.CENTER);
        sub.setPadding(0, dp(6), 0, 0);
        root.addView(sub);


        formBox = new LinearLayout(activity);
        formBox.setOrientation(LinearLayout.VERTICAL);
        formBox.setPadding(0, dp(10), 0, 0);
        root.addView(formBox);

        errorText = UiKit.label(activity, "", 13.5f, false,
                UiKit.danger(activity));
        errorText.setPadding(0, dp(10), 0, 0);
        errorText.setVisibility(View.GONE);
        root.addView(errorText);

        TextView note = UiKit.label(activity,
                AccountCore.localAccountNote(), 12.5f, false,
                UiKit.textMuted(activity));
        note.setPadding(0, dp(18), 0, 0);
        note.setLineSpacing(0, 1.45f);
        root.addView(note);

        renderForm();
        return overlay;
    }

    private void showError(String text) {
        errorText.setText(text);
        errorText.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private EditText field(String hint, int inputType) {
        EditText et = new EditText(activity);
        et.setHint(hint);
        et.setInputType(inputType);
        et.setSingleLine(true);
        UiKit.styleInput(activity, et);
        formBox.addView(et);
        return et;
    }

    private void renderForm() {
        formBox.removeAllViews();
        showError("");
        renderLogin();
        UiKit.styleTree(activity, formBox);
    }

    private void renderLogin() {
        EditText passwordEt = field("应用锁密码",
                InputType.TYPE_CLASS_TEXT
                        | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        Button loginBtn = UiKit.bigButton(activity, "解锁",
                UiKit.accent(activity));
        loginBtn.setOnClickListener(v -> {
            AccountManager.LoginOutcome out = AccountManager.unlock(
                    activity, passwordEt.getText().toString());
            switch (out.result) {
                case OK:
                    done.onLoggedIn();
                    break;
                case LOCKED:
                    showError(AccountCore.lockText(out.lockedMs));
                    break;
                default:
                    showError("密码不对，再检查一下。");
                    break;
            }
        });
        formBox.addView(loginBtn);

        if (FingerprintCore.shouldPrompt(
                AccountManager.appLockEnabled(activity),
                AccountManager.fingerprintEnabled(activity),
                BiometricLock.capability(activity))) {
            Button fpBtn = UiKit.bigButton(activity, "指纹解锁",
                    UiKit.accent(activity));
            fpBtn.setOnClickListener(v -> promptFingerprint());
            formBox.addView(fpBtn);
            // Open straight into the fingerprint sheet; the
            // password field below stays as the fallback.
            formBox.post(this::promptFingerprint);
        }
        LinearLayout row = UiKit.row(activity);
        Button forgotBtn = UiKit.smallButton(activity, "忘记密码");
        forgotBtn.setOnClickListener(v -> showRecoveryDialog());
        row.addView(forgotBtn);
        formBox.addView(row);
    }

    private boolean fpPrompting;

    private void promptFingerprint() {
        if (fpPrompting || activity.isFinishing()) return;
        fpPrompting = true;
        BiometricLock.prompt(activity, "指纹解锁",
                "按一下指纹打开手机服务器，不行就点「用密码」",
                new BiometricLock.Callback() {
                    @Override public void onSuccess() {
                        fpPrompting = false;
                        AccountManager.unlockWithBiometric(activity);
                        done.onLoggedIn();
                    }
                    @Override public void onError(int code) {
                        fpPrompting = false;
                        String text = FingerprintCore.errorText(code);
                        if (!text.isEmpty()) showError(text);
                    }
                    @Override public void onFailed() {
                        showError("指纹没认出来，再按一次，"
                                + "或输应用锁密码。");
                    }
                });
    }

    private void showRecoveryDialog() {
        AccountCore.Account a = AccountManager.account(activity);
        if (a == null) return;
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        TextView q = UiKit.label(activity, a.recoveryQuestion,
                14.5f, false, UiKit.textPrimary(activity));
        box.addView(q);
        EditText answerEt = new EditText(activity);
        answerEt.setHint("你的答案");
        UiKit.styleInput(activity, answerEt);
        box.addView(answerEt);
        EditText newEt = new EditText(activity);
        newEt.setHint("新密码（至少 6 位）");
        newEt.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        UiKit.styleInput(activity, newEt);
        box.addView(newEt);
        TextView warn = UiKit.label(activity,
                "应用锁没有服务器帮你找回。答案也忘了的话，"
                        + "只能清除 APP 数据重来，网站数据会一起没，"
                        + "所以先想想答案。",
                12.5f, false, UiKit.textMuted(activity));
        warn.setLineSpacing(0, 1.4f);
        box.addView(warn);
        new AlertDialog.Builder(activity)
                .setTitle("找回应用锁密码")
                .setView(box)
                .setPositiveButton("重置密码", (d, w) -> {
                    String err = AccountCore.validatePassword(
                            newEt.getText().toString());
                    if (!err.isEmpty()) {
                        showError(err);
                        return;
                    }
                    boolean ok = AccountManager.resetWithRecovery(
                            activity, answerEt.getText().toString(),
                            newEt.getText().toString());
                    if (ok) {
                        UiKit.toast(activity, "应用锁密码已重置。");
                        done.onLoggedIn();
                    } else {
                        showError("答案不对，再想想。");
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** Setup dialog: set lock password + recovery question. */
    public static void showSetupLockDialog(Activity activity,
                                           Runnable after) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = UiKit.dp(activity, 20);
        box.setPadding(pad, UiKit.dp(activity, 8), pad, 0);
        TextView note = UiKit.label(activity,
                AccountCore.localAccountNote(), 13, false,
                UiKit.textMuted(activity));
        note.setLineSpacing(0, 1.4f);
        box.addView(note);
        EditText pwEt = new EditText(activity);
        pwEt.setHint("应用锁密码（至少 6 位）");
        pwEt.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        UiKit.styleInput(activity, pwEt);
        box.addView(pwEt);
        EditText confirmEt = new EditText(activity);
        confirmEt.setHint("再填一次密码");
        confirmEt.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        UiKit.styleInput(activity, confirmEt);
        box.addView(confirmEt);
        String[] question = {AccountCore.RECOVERY_QUESTIONS[0]};
        Button qBtn = UiKit.secondaryBigButton(activity, question[0]);
        qBtn.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        qBtn.setOnClickListener(v -> new AlertDialog.Builder(activity)
                .setTitle("选一个找回问题")
                .setItems(AccountCore.RECOVERY_QUESTIONS, (d, which) -> {
                    question[0] = AccountCore.RECOVERY_QUESTIONS[which];
                    qBtn.setText(question[0]);
                }).show());
        box.addView(qBtn);
        EditText answerEt = new EditText(activity);
        answerEt.setHint("找回问题的答案（记牢）");
        UiKit.styleInput(activity, answerEt);
        box.addView(answerEt);
        new AlertDialog.Builder(activity)
                .setTitle("开启应用锁")
                .setView(box)
                .setPositiveButton("开启", (d, w) -> {
                    String err = AccountCore.validatePassword(
                            pwEt.getText().toString());
                    if (!err.isEmpty()) { UiKit.toast(activity, err); return; }
                    if (!pwEt.getText().toString()
                            .equals(confirmEt.getText().toString())) {
                        UiKit.toast(activity, "两次填的密码不一样。");
                        return;
                    }
                    if (answerEt.getText().toString().trim().length() < 2) {
                        UiKit.toast(activity, "找回答案至少 2 个字，记牢它。");
                        return;
                    }
                    boolean ok = AccountManager.setupLock(activity,
                            pwEt.getText().toString(), question[0],
                            answerEt.getText().toString());
                    UiKit.toast(activity, ok
                            ? "应用锁已开启，下次打开要输密码。"
                            : "没开启成功，再试一次。");
                    if (ok && after != null) after.run();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** Verify current password, then run action (disable/delete). */
    public static void showVerifyDialog(Activity activity, String title,
                                        String message, Runnable action) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = UiKit.dp(activity, 20);
        box.setPadding(pad, UiKit.dp(activity, 8), pad, 0);
        TextView msg = UiKit.label(activity, message, 14, false,
                UiKit.textMuted(activity));
        msg.setLineSpacing(0, 1.4f);
        box.addView(msg);
        EditText pwEt = new EditText(activity);
        pwEt.setHint("应用锁密码");
        pwEt.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        UiKit.styleInput(activity, pwEt);
        box.addView(pwEt);
        new AlertDialog.Builder(activity)
                .setTitle(title)
                .setView(box)
                .setPositiveButton("确认", (d, w) -> {
                    AccountManager.LoginOutcome out =
                            AccountManager.unlock(activity,
                                    pwEt.getText().toString());
                    if (out.result == AccountManager.LoginResult.OK) {
                        action.run();
                    } else if (out.result
                            == AccountManager.LoginResult.LOCKED) {
                        UiKit.toast(activity,
                                AccountCore.lockText(out.lockedMs));
                    } else {
                        UiKit.toast(activity, "密码不对，没改。");
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** Change-password dialog used from the 我的 app-lock card. */
    public static void showChangePasswordDialog(Activity activity) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = UiKit.dp(activity, 20);
        box.setPadding(pad, UiKit.dp(activity, 8), pad, 0);
        EditText oldEt = new EditText(activity);
        oldEt.setHint("现在的密码");
        oldEt.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        UiKit.styleInput(activity, oldEt);
        box.addView(oldEt);
        EditText newEt = new EditText(activity);
        newEt.setHint("新密码（至少 6 位）");
        newEt.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        UiKit.styleInput(activity, newEt);
        box.addView(newEt);
        EditText confirmEt = new EditText(activity);
        confirmEt.setHint("再填一次新密码");
        confirmEt.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        UiKit.styleInput(activity, confirmEt);
        box.addView(confirmEt);
        new AlertDialog.Builder(activity)
                .setTitle("修改应用锁密码")
                .setView(box)
                .setPositiveButton("保存", (d, w) -> {
                    String err = AccountCore.validatePassword(
                            newEt.getText().toString());
                    if (!err.isEmpty()) {
                        UiKit.toast(activity, err);
                        return;
                    }
                    if (!newEt.getText().toString()
                            .equals(confirmEt.getText().toString())) {
                        UiKit.toast(activity, "两次填的新密码不一样。");
                        return;
                    }
                    boolean ok = AccountManager.changePassword(activity,
                            oldEt.getText().toString(),
                            newEt.getText().toString());
                    UiKit.toast(activity, ok
                            ? "应用锁密码已改好，下次解锁用新密码。"
                            : "现在的密码不对，没改。");
                })
                .setNegativeButton("取消", null)
                .show();
    }
}
