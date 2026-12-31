package com.phoneserver.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.view.inputmethod.EditorInfo;

import com.phoneserver.app.core.AccountCore;
import com.phoneserver.app.core.FingerprintCore;
import com.phoneserver.app.core.SecurityCore;

/**
 * v2.9.1 optional app-lock unlock page (v2.9.0 forced login was
 * removed: a single-device account cannot sync to a new phone).
 * Only shown when the user turned the app lock on in 我的.
 * Overlay only: website/notifications/payment keep running.
 *
 * v4.2.7: top art is the v4.2.1 launcher icon (cloud + server
 * + phone + WeChat/Alipay shield) via UiKit.logoView, not the
 * old hand-drawn cabinet glyph; glass card, fingerprint first,
 * password fallback, forgot-password as a quiet tertiary action.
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
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setPadding(dp(20), dp(40), dp(20), dp(28));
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

        // v4.2.7: the v4.2.1 launcher art itself (cloud + server
        // + phone + WeChat/Alipay shield, @mipmap/ic_launcher via
        // UiKit.logoView) on a glass plate. The old blue tile with
        // the hand-drawn white cabinet glyph is gone, so the lock
        // page, desktop icon and brand bar finally show one icon.
        FrameLayout plate = new FrameLayout(activity);
        plate.setBackground(UiKit.glassStrong(activity, 28));
        plate.setElevation(dp(4));
        LinearLayout.LayoutParams plateLp =
                new LinearLayout.LayoutParams(dp(108), dp(108));
        plateLp.gravity = Gravity.CENTER_HORIZONTAL;
        plate.setLayoutParams(plateLp);
        ImageView logo = UiKit.logoView(activity, 92);
        logo.setContentDescription("VEYR 图标");
        FrameLayout.LayoutParams logoLp = new FrameLayout.LayoutParams(
                dp(92), dp(92), Gravity.CENTER);
        logo.setLayoutParams(logoLp);
        plate.addView(logo);
        root.addView(plate);

        TextView title = UiKit.label(activity, "VEYR", 20, true,
                UiKit.textPrimary(activity));
        title.setGravity(Gravity.CENTER);
        title.setSingleLine(false);
        title.setEllipsize(null);
        title.setPadding(dp(8), dp(16), dp(8), 0);
        LinearLayout.LayoutParams titleLp =
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
        title.setLayoutParams(titleLp);
        root.addView(title);

        boolean systemLock = AccountManager.systemLockEnabled(activity);
        boolean fp = FingerprintCore.shouldPrompt(
                AccountManager.appLockEnabled(activity),
                AccountManager.fingerprintEnabled(activity),
                BiometricLock.capability(activity));
        TextView sub = UiKit.label(activity,
                systemLock
                        ? "用指纹、人脸或手机锁屏密码验证"
                        : fp ? "指纹优先：按指纹就能进，也可以用密码"
                        : "应用锁已开启，输密码解锁",
                13.5f, false, UiKit.textMuted(activity));
        sub.setGravity(Gravity.CENTER);
        sub.setSingleLine(false);
        sub.setEllipsize(null);
        sub.setLineSpacing(0, 1.4f);
        sub.setPadding(dp(12), dp(6), dp(12), 0);
        LinearLayout.LayoutParams subLp =
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
        sub.setLayoutParams(subLp);
        root.addView(sub);

        // Glass card holding the whole unlock form, so the
        // password field and buttons read as one group over the
        // aurora canvas in both light and dark themes.
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(UiKit.glassStrong(activity, 24));
        card.setElevation(dp(3));
        card.setPadding(dp(18), dp(18), dp(18), dp(16));
        LinearLayout.LayoutParams cardLp =
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.topMargin = dp(22);
        card.setLayoutParams(cardLp);
        root.addView(card);

        formBox = new LinearLayout(activity);
        formBox.setOrientation(LinearLayout.VERTICAL);
        card.addView(formBox);

        // Error stays inside the card, in a tinted pill, wrapped
        // in full (never truncated) and actually in danger color:
        // UiKit.label neutralizes text color, so set it after.
        errorText = UiKit.label(activity, "", 13.5f, false,
                UiKit.danger(activity));
        errorText.setTextColor(UiKit.danger(activity));
        errorText.setGravity(Gravity.CENTER);
        errorText.setSingleLine(false);
        errorText.setEllipsize(null);
        errorText.setLineSpacing(0, 1.4f);
        errorText.setPadding(dp(12), dp(10), dp(12), dp(10));
        android.graphics.drawable.GradientDrawable errBg =
                new android.graphics.drawable.GradientDrawable();
        int danger = UiKit.danger(activity);
        errBg.setColor(android.graphics.Color.argb(28,
                android.graphics.Color.red(danger),
                android.graphics.Color.green(danger),
                android.graphics.Color.blue(danger)));
        errBg.setCornerRadius(dp(14));
        errBg.setStroke(Math.max(1, dp(1)),
                android.graphics.Color.argb(120,
                        android.graphics.Color.red(danger),
                        android.graphics.Color.green(danger),
                        android.graphics.Color.blue(danger)));
        errorText.setBackground(errBg);
        LinearLayout.LayoutParams errLp =
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
        errLp.topMargin = dp(12);
        errorText.setLayoutParams(errLp);
        errorText.setVisibility(View.GONE);
        card.addView(errorText);

        TextView note = UiKit.label(activity,
                AccountCore.localAccountNote(), 12.5f, false,
                UiKit.textMuted(activity));
        note.setGravity(Gravity.CENTER);
        note.setSingleLine(false);
        note.setEllipsize(null);
        note.setPadding(dp(10), dp(16), dp(10), 0);
        note.setLineSpacing(0, 1.45f);
        LinearLayout.LayoutParams noteLp =
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
        note.setLayoutParams(noteLp);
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
        if ((inputType & InputType.TYPE_TEXT_VARIATION_PASSWORD) != 0) {
            UiKit.addSecretEye(activity, et);
        }
        formBox.addView(et);
        return et;
    }

    private void renderForm() {
        formBox.removeAllViews();
        showError("");
        renderLogin();
        UiKit.styleTree(activity, formBox);
    }

    /**
     * v4.2.7 button hierarchy: fingerprint is the one primary
     * action when it is on (and opens by itself), password is
     * the clearly-labelled fallback below an 「或用密码解锁」
     * divider, and 忘记密码 is a quiet centered tertiary pill.
     * Without fingerprint, password + 解锁 is the primary path.
     * Every label wraps in full; nothing is truncated.
     */
    private boolean systemPromptedOnce;

    /** v6.4.0: system biometric / lock-screen credential gate. */
    private void renderSystemLogin() {
        boolean bio = AccountManager.biometricEnabled(activity)
                && BiometricLock.capability(activity)
                        == FingerprintCore.CAP_OK;
        boolean cred = AccountManager.deviceCredentialEnabled(activity)
                && BiometricLock.isDeviceSecure(activity);
        String label = bio && cred ? "指纹 / 人脸 / 锁屏密码验证"
                : bio ? "指纹 / 人脸验证"
                : "手机锁屏密码验证";
        Button sysBtn = UiKit.bigButton(activity, label,
                UiKit.accent(activity));
        sysBtn.setContentDescription(label);
        sysBtn.setOnClickListener(v -> promptSystemAuth());
        formBox.addView(sysBtn);
        TextView note = UiKit.label(activity,
                "验证由手机系统完成，VEYR 不保存指纹、"
                        + "人脸或锁屏密码。取消验证会保持锁定。",
                12.5f, false, UiKit.textMuted(activity));
        note.setGravity(Gravity.CENTER);
        note.setSingleLine(false);
        note.setEllipsize(null);
        note.setLineSpacing(0, 1.4f);
        note.setPadding(dp(8), dp(12), dp(8), 0);
        formBox.addView(note);
        if (!BiometricLock.isDeviceSecure(activity)
                || (AccountManager.biometricEnabled(activity)
                        && BiometricLock.capability(activity)
                                == FingerprintCore.CAP_NONE_ENROLLED)) {
            Button settingsBtn = UiKit.smallButton(activity,
                    "去手机设置");
            settingsBtn.setOnClickListener(v -> {
                if (!BiometricLock.openBiometricEnroll(activity)) {
                    showError("打不开系统设置，请手动打开手机"
                            + "「设置 → 安全」录入或设置锁屏密码。");
                }
            });
            LinearLayout.LayoutParams lp =
                    new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.gravity = Gravity.CENTER_HORIZONTAL;
            lp.topMargin = dp(12);
            settingsBtn.setLayoutParams(lp);
            formBox.addView(settingsBtn);
        }
        if (!systemPromptedOnce) {
            systemPromptedOnce = true;
            formBox.post(this::promptSystemAuth);
        }
    }

    private void promptSystemAuth() {
        if (fpPrompting || activity.isFinishing()) return;
        fpPrompting = true;
        boolean bio = AccountManager.biometricEnabled(activity);
        boolean cred = AccountManager.deviceCredentialEnabled(activity);
        BiometricLock.promptSystem(activity, "验证身份",
                "验证后打开 VEYR", bio, cred,
                new BiometricLock.Callback() {
                    @Override public void onSuccess() {
                        fpPrompting = false;
                        AccountManager.unlockWithSystemAuth(activity);
                        done.onLoggedIn();
                    }
                    @Override public void onError(int code) {
                        fpPrompting = false;
                        showError(SecurityCore.systemErrorText(code));
                    }
                    @Override public void onFailed() {
                        showError("没认出来，再试一次，"
                                + "或用手机锁屏密码。");
                    }
                });
    }

    private void renderLogin() {
        if (AccountManager.systemLockEnabled(activity)) {
            renderSystemLogin();
            if (!AccountManager.appLockEnabled(activity)) return;
            TextView divider = UiKit.label(activity,
                    "或用旧版应用锁密码", 12.5f, false,
                    UiKit.textMuted(activity));
            divider.setGravity(Gravity.CENTER);
            divider.setSingleLine(false);
            divider.setEllipsize(null);
            divider.setPadding(dp(8), dp(16), dp(8), 0);
            formBox.addView(divider);
        }
        boolean fp = FingerprintCore.shouldPrompt(
                AccountManager.appLockEnabled(activity),
                AccountManager.fingerprintEnabled(activity),
                BiometricLock.capability(activity));

        if (fp) {
            Button fpBtn = UiKit.bigButton(activity, "指纹解锁",
                    UiKit.accent(activity));
            fpBtn.setContentDescription("指纹解锁");
            LinearLayout.LayoutParams fpLp =
                    (LinearLayout.LayoutParams) fpBtn.getLayoutParams();
            fpLp.topMargin = dp(2);
            fpBtn.setLayoutParams(fpLp);
            fpBtn.setOnClickListener(v -> promptFingerprint());
            formBox.addView(fpBtn);

            TextView divider = UiKit.label(activity, "或用密码解锁",
                    12.5f, false, UiKit.textMuted(activity));
            divider.setGravity(Gravity.CENTER);
            divider.setSingleLine(false);
            divider.setEllipsize(null);
            divider.setPadding(dp(8), dp(16), dp(8), 0);
            formBox.addView(divider);
        }

        EditText passwordEt = field("应用锁密码",
                InputType.TYPE_CLASS_TEXT
                        | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        passwordEt.setContentDescription("应用锁密码");
        passwordEt.setMinHeight(dp(56));
        passwordEt.setImeOptions(EditorInfo.IME_ACTION_DONE);
        passwordEt.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                tryPassword(passwordEt);
                return true;
            }
            return false;
        });

        Button loginBtn = fp
                ? UiKit.secondaryBigButton(activity, "密码解锁")
                : UiKit.bigButton(activity, "解锁",
                        UiKit.accent(activity));
        loginBtn.setContentDescription(fp ? "密码解锁" : "解锁");
        LinearLayout.LayoutParams loginLp =
                (LinearLayout.LayoutParams) loginBtn.getLayoutParams();
        loginLp.topMargin = dp(2);
        loginBtn.setLayoutParams(loginLp);
        loginBtn.setOnClickListener(v -> tryPassword(passwordEt));
        formBox.addView(loginBtn);

        Button forgotBtn = UiKit.smallButton(activity, "忘记密码");
        forgotBtn.setContentDescription("忘记密码");
        forgotBtn.setMinHeight(dp(48));
        LinearLayout.LayoutParams forgotLp =
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
        forgotLp.gravity = Gravity.CENTER_HORIZONTAL;
        forgotLp.topMargin = dp(12);
        forgotBtn.setLayoutParams(forgotLp);
        forgotBtn.setOnClickListener(v -> showRecoveryDialog());
        formBox.addView(forgotBtn);

        if (fp) {
            // Open straight into the fingerprint sheet; the
            // password field below stays as the fallback.
            formBox.post(this::promptFingerprint);
        }
    }

    private void tryPassword(EditText passwordEt) {
        String password = passwordEt.getText().toString();
        if (password.isEmpty()) {
            showError("先输应用锁密码，再点解锁。");
            passwordEt.requestFocus();
            return;
        }
        AccountManager.LoginOutcome out = AccountManager.unlock(
                activity, password);
        switch (out.result) {
            case OK:
                done.onLoggedIn();
                break;
            case LOCKED:
                showError(AccountCore.lockText(out.lockedMs));
                break;
            default:
                showError("密码不对，再检查一下。");
                passwordEt.requestFocus();
                passwordEt.selectAll();
                break;
        }
    }

    private boolean fpPrompting;

    private void promptFingerprint() {
        if (fpPrompting || activity.isFinishing()) return;
        fpPrompting = true;
        BiometricLock.prompt(activity, "指纹解锁",
                "按一下指纹打开 VEYR，不行就点「用密码」",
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
        newEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        UiKit.addSecretEye(activity, newEt);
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
        pwEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        UiKit.addSecretEye(activity, pwEt);
        UiKit.styleInput(activity, pwEt);
        box.addView(pwEt);
        EditText confirmEt = new EditText(activity);
        confirmEt.setHint("再填一次密码");
        confirmEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        UiKit.addSecretEye(activity, confirmEt);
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
        pwEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        UiKit.addSecretEye(activity, pwEt);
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
        oldEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        UiKit.addSecretEye(activity, oldEt);
        UiKit.styleInput(activity, oldEt);
        box.addView(oldEt);
        EditText newEt = new EditText(activity);
        newEt.setHint("新密码（至少 6 位）");
        newEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        UiKit.addSecretEye(activity, newEt);
        UiKit.styleInput(activity, newEt);
        box.addView(newEt);
        EditText confirmEt = new EditText(activity);
        confirmEt.setHint("再填一次新密码");
        confirmEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        UiKit.addSecretEye(activity, confirmEt);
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
