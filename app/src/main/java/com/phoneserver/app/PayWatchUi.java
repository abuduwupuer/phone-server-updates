package com.phoneserver.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import com.phoneserver.app.core.PayHealCore;
import com.phoneserver.app.core.PayOutboxCore;
import com.phoneserver.app.core.PayQrCore;
import com.phoneserver.app.core.PaySetupCore;
import com.phoneserver.app.core.SiteStore;

import java.io.File;
import java.io.InputStream;
import java.util.List;

/**
 * 「收款系统」settings dialog (v2.6.1; v2.5.8 V免签 listener):
 * upload the WeChat / Alipay personal collection QR images right
 * here (synced to the bound site for checkout/recharge display),
 * payee name, notification access guide, on/off switch, bound
 * site picker, shared secret (generate / copy), test callback,
 * battery whitelist entry, today's confirmed totals and the
 * latest receipt records. Reachable from the easy home card and
 * from the advanced tools page.
 */
public final class PayWatchUi {

    /** Activity-result codes, dispatched by MainActivity. */
    public static final int REQ_PICK_WECHAT_QR = 51;
    public static final int REQ_PICK_ALIPAY_QR = 52;

    // Pending gallery pick: which channel, and how to repaint the
    // dialog when the pick returns. Cleared on every result, so a
    // cancelled pick has no side effects.
    private static String pendingChannel = null;
    private static Runnable pendingRefresh = null;

    private PayWatchUi() { }

    public static boolean isQrPickRequest(int requestCode) {
        return requestCode == REQ_PICK_WECHAT_QR
                || requestCode == REQ_PICK_ALIPAY_QR;
    }

    /**
     * Gallery result forwarded from MainActivity.onActivityResult.
     * Cancel / no image: nothing changes. A picked image is
     * validated, saved to the APP-private folder and synced to the
     * bound site on a background thread.
     */
    public static void onPickResult(Activity activity, int requestCode,
                                    int resultCode, Intent data) {
        String channel = requestCode == REQ_PICK_ALIPAY_QR
                ? PayQrCore.CHANNEL_ALIPAY : PayQrCore.CHANNEL_WECHAT;
        Runnable refresh = pendingRefresh;
        pendingChannel = null;
        pendingRefresh = null;
        if (resultCode != Activity.RESULT_OK || data == null
                || data.getData() == null) {
            return; // cancelled: no side effects
        }
        Uri uri = data.getData();
        String label = PayQrCore.channelLabel(channel);
        new Thread(() -> {
            String err;
            try {
                try {
                    activity.getContentResolver()
                            .takePersistableUriPermission(uri,
                                    Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } catch (Throwable ignored) { }
                InputStream in = activity.getContentResolver()
                        .openInputStream(uri);
                if (in == null) {
                    // Some gallery providers only serve a descriptor.
                    android.os.ParcelFileDescriptor pfd = activity
                            .getContentResolver()
                            .openFileDescriptor(uri, "r");
                    if (pfd != null) {
                        in = new android.os.ParcelFileDescriptor
                                .AutoCloseInputStream(pfd);
                    }
                }
                if (in == null) {
                    err = "相册没把这张图交给 APP（类型 "
                            + activity.getContentResolver().getType(uri)
                            + "），请先把收款码截图存到相册再选；"
                            + "还不行把这条截图发我。";
                } else {
                    try (InputStream stream = in) {
                        err = PayWatch.saveQrImage(activity, channel,
                                stream, activity.getContentResolver()
                                        .getType(uri));
                    }
                }
            } catch (Throwable e) {
                String why = e instanceof SecurityException
                        ? "相册没给读取权限"
                        : e instanceof java.io.FileNotFoundException
                        ? "相册里这张图找不到了"
                        : "读取中途断了";
                err = "读不到这张图（" + why + "），"
                        + "请重新从相册选一次；"
                        + "还不行把这条截图发我。";
            }
            final String result = err;
            new Handler(Looper.getMainLooper()).post(() -> {
                if (activity.isFinishing()
                        || activity.isDestroyed()) return;
                if (result == null) {
                    // v4.1.4: uploading a QR is the user's whole
                    // job — switch, binding, secret, sync and
                    // listener connection happen by themselves.
                    PayHeal.autoSetup(activity);
                }
                UiKit.toast(activity, result == null
                        ? label + "收款码已保存，收款已自动打开，"
                                + PayWatch.syncStatus(activity)
                        : result);
                if (refresh != null) refresh.run();
            });
        }, "payqr-save").start();
    }

    /** One channel's upload block: preview + status + buttons. */
    private static final class QrBlock {
        final String channel;
        ImageView preview;
        TextView status;
        Button pickBtn;
        Button deleteBtn;

        QrBlock(String channel) { this.channel = channel; }
    }

    public static void show(Activity activity) {
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = UiKit.dp(activity, 20);
        root.setPadding(pad, UiKit.dp(activity, 8), pad, UiKit.dp(activity, 8));

        // v4.1.4 省心版: like the server — upload and start.
        // Only essential steps stay visible; the old long
        // instructions and complex settings are locked away
        // under 高级设置 at the bottom, collapsed by default.
        TextView intro = UiKit.label(activity,
                "传好收款码，点一键开通，其余 APP 自己弄好："
                + "顾客付款后自动确认、自动发卡，连接断了自己修复。"
                + "旧的详细说明在最下面「高级设置」里，一般不用看。",
                13.5f, false, UiKit.textMuted(activity));
        root.addView(intro);
        TextView healStatus = UiKit.label(activity, "", 16, true,
                UiKit.textPrimary(activity));
        healStatus.setSingleLine(false);
        healStatus.setPadding(0, UiKit.dp(activity, 10), 0, 0);
        root.addView(healStatus);
        Button healBtn = UiKit.bigButton(activity, "一键开通收款",
                UiKit.primaryFill(activity));
        healBtn.setSingleLine(false);
        root.addView(healBtn);
        // Advanced body: built alongside, attached folded at end.
        LinearLayout advanced = new LinearLayout(activity);
        advanced.setOrientation(LinearLayout.VERTICAL);

        // ---- v2.10 收款开通检查: uploading QR codes alone is not
        // enough; every item below is read from real phone state.
        root.addView(sectionTitle(activity, "只剩这几步要你动手"));
        TextView checkTitle = UiKit.label(activity, "", 14, true,
                UiKit.textPrimary(activity));
        root.addView(checkTitle);
        TextView checkHint = UiKit.label(activity,
                "开关、绑商城、生成密钥、同步收款码，APP 都自己弄好了。"
                + "下面是只有你能做的几步，点按钮照着开就行。",
                13, false, UiKit.textMuted(activity));
        checkHint.setPadding(0, UiKit.dp(activity, 4), 0, 0);
        root.addView(checkHint);
        LinearLayout checkList = new LinearLayout(activity);
        checkList.setOrientation(LinearLayout.VERTICAL);
        root.addView(checkList);
        LinearLayout checkRow = UiKit.row(activity);
        Button checkRefreshBtn = UiKit.smallButton(activity, "刷新检查");
        Button testGuideBtn = UiKit.smallButton(activity, "测试一笔怎么做");
        Button troubleBtn = UiKit.smallButton(activity, "付了没自动确认");
        checkRow.addView(checkRefreshBtn);
        checkRow.addView(testGuideBtn);
        checkRow.addView(troubleBtn);
        advanced.addView(checkRow);
        testGuideBtn.setOnClickListener(v -> showTextDialog(activity,
                "测试一笔怎么做", PaySetupCore.TEST_GUIDE));
        troubleBtn.setOnClickListener(v -> showTextDialog(activity,
                "付了没自动确认怎么办", PaySetupCore.TROUBLESHOOT));
        advanced.addView(sectionTitle(activity,
                "完整开通检查（高级）"));
        TextView advCheckTitle = UiKit.label(activity, "", 14, true,
                UiKit.textPrimary(activity));
        advanced.addView(advCheckTitle);
        LinearLayout advCheckList = new LinearLayout(activity);
        advCheckList.setOrientation(LinearLayout.VERTICAL);
        advanced.addView(advCheckList);

        // ---- 1. upload collection QR codes ----
        root.addView(sectionTitle(activity, "上传收款码（传一个就行）"));
        QrBlock wechat = qrBlock(activity, root, PayQrCore.CHANNEL_WECHAT);
        QrBlock alipay = qrBlock(activity, root, PayQrCore.CHANNEL_ALIPAY);

        TextView payeeLabel = UiKit.label(activity,
                "收款人姓名（显示在收款码下面，让顾客核对，可不填）",
                13.5f, false, UiKit.textMuted(activity));
        payeeLabel.setPadding(0, UiKit.dp(activity, 12), 0, 0);
        advanced.addView(payeeLabel);
        EditText payeeInput = new EditText(activity);
        payeeInput.setHint("比如：张三");
        payeeInput.setSingleLine(true);
        payeeInput.setText(PayWatch.payee(activity));
        UiKit.styleInput(activity, payeeInput);
        advanced.addView(payeeInput);
        LinearLayout payeeRow = UiKit.row(activity);
        Button payeeBtn = UiKit.smallButton(activity, "保存收款人姓名");
        payeeRow.addView(payeeBtn);
        advanced.addView(payeeRow);

        TextView syncLine = UiKit.label(activity, "", 13, false,
                UiKit.textMuted(activity));
        syncLine.setPadding(0, UiKit.dp(activity, 8), 0, 0);
        root.addView(syncLine);

        // ---- 2. auto-confirm listener ----
        advanced.addView(sectionTitle(activity, "自动确认详细设置"));
        TextView status = UiKit.label(activity, "", 14, true,
                UiKit.textPrimary(activity));
        advanced.addView(status);

        Switch toggle = new Switch(activity);
        toggle.setText("开启收款监听（到账自动确认订单）");
        toggle.setTextSize(15);
        toggle.setTextColor(UiKit.textPrimary(activity));
        toggle.setPadding(0, UiKit.dp(activity, 10), 0, UiKit.dp(activity, 4));
        advanced.addView(toggle);

        TextView siteLine = UiKit.label(activity, "", 13.5f, false,
                UiKit.textMuted(activity));
        siteLine.setPadding(0, UiKit.dp(activity, 8), 0, 0);
        advanced.addView(siteLine);

        Button accessBtn = UiKit.smallButton(activity, "开通知使用权");
        Button siteBtn = UiKit.smallButton(activity, "选择绑定网站");
        LinearLayout advRow1 = UiKit.row(activity);
        advRow1.addView(siteBtn);
        advanced.addView(advRow1);

        TextView secretLine = UiKit.label(activity, "", 13, false,
                UiKit.textMuted(activity));
        secretLine.setTextIsSelectable(true);
        secretLine.setPadding(0, UiKit.dp(activity, 10), 0, 0);
        advanced.addView(secretLine);

        Button copyBtn = UiKit.smallButton(activity, "复制密钥");
        Button regenBtn = UiKit.smallButton(activity, "重新生成密钥");
        Button testBtn = UiKit.smallButton(activity, "测试回调");
        Button batteryBtn = UiKit.smallButton(activity, "保活设置");
        // Essential actions stay visible; the rest is advanced.
        root.addView(sectionTitle(activity, "密钥填到商城后台"));
        TextView secretHint = UiKit.label(activity,
                "点「复制密钥」，到商城后台 → 支付设置 → "
                + "V免签自动确认，打开开关粘贴保存，只填这一次。"
                + "填好点「测试回调」，显示商城已收到就通了。",
                13, false, UiKit.textMuted(activity));
        secretHint.setPadding(0, UiKit.dp(activity, 4), 0, 0);
        root.addView(secretHint);
        LinearLayout essentialRow = UiKit.row(activity);
        essentialRow.addView(accessBtn);
        essentialRow.addView(copyBtn);
        essentialRow.addView(testBtn);
        root.addView(essentialRow);
        LinearLayout advRow2 = UiKit.row(activity);
        advRow2.addView(regenBtn);
        advRow2.addView(batteryBtn);
        advanced.addView(advRow2);

        TextView steps = UiKit.label(activity,
                "开通步骤：\n"
                + "1. 在上面上传微信、支付宝收款码（先在微信/支付宝里"
                + "保存收款码图片到相册，再点「上传」选它），"
                + "收款码不用再去商城后台上传\n"
                + "2. 点「开通知使用权」，在系统设置里允许本 APP 读取通知，"
                + "再打开上面的「开启收款监听」开关，绑定你的商城网站\n"
                + "3. 复制密钥，到商城后台 → 支付设置 → V免签自动确认，"
                + "打开开关并粘贴同一个密钥，保存（只需填这一次）\n"
                + "4. 回到这里点「测试回调」，显示商城已收到就通了\n"
                + "5. 自己下一单试：付款金额会带几分钱尾数，必须按"
                + "页面显示的金额一分不差地付，付完自动发卡\n"
                + "微信和支付宝要装在这台手机上，并打开收款到账通知。",
                13, false, UiKit.textMuted(activity));
        steps.setPadding(0, UiKit.dp(activity, 12), 0, 0);
        advanced.addView(steps);

        // ---- 3. statistics + recent receipts ----
        advanced.addView(sectionTitle(activity, "收款统计"));
        TextView todayLine = UiKit.label(activity, "", 13.5f,
                false, UiKit.textPrimary(activity));
        todayLine.setSingleLine(false);
        advanced.addView(todayLine);
        TextView recordsTitle = UiKit.label(activity, "最近到账记录",
                14, true, UiKit.textPrimary(activity));
        recordsTitle.setPadding(0, UiKit.dp(activity, 10), 0, 0);
        advanced.addView(recordsTitle);
        TextView records = UiKit.label(activity, "暂无记录", 12.5f,
                false, UiKit.textMuted(activity));
        records.setPadding(0, UiKit.dp(activity, 4), 0, 0);
        advanced.addView(records);
        // v2.9.2: grow with content — newest few first, expand
        // for the rest, instead of all 30 lines up front.
        final boolean[] recordsExpanded = {false};
        Button recordsToggle = UiKit.smallButton(activity, "展开全部");
        recordsToggle.setVisibility(View.GONE);
        advanced.addView(recordsToggle);
        // v3.5.0: persistent outbox status + manual retry entry.
        // Empty (all confirmed) takes no space.
        TextView outboxLine = UiKit.label(activity, "", 13, false,
                UiKit.textMuted(activity));
        outboxLine.setPadding(0, UiKit.dp(activity, 8), 0, 0);
        outboxLine.setVisibility(View.GONE);
        advanced.addView(outboxLine);
        Button outboxRetryBtn = UiKit.smallButton(activity,
                "重试没确认的到账");
        outboxRetryBtn.setVisibility(View.GONE);
        advanced.addView(outboxRetryBtn);
        // v3.6.0 manual workbench: one block per MANUAL/FAILED
        // receipt with pick-order confirm / reject / resend.
        // Empty takes no space.
        LinearLayout workbench = new LinearLayout(activity);
        workbench.setOrientation(LinearLayout.VERTICAL);
        advanced.addView(workbench);

        final Runnable[] refreshRef = new Runnable[1];
        Runnable refresh = () -> {
          if (activity.isFinishing() || activity.isDestroyed()) return;
          try {
            buildChecklist(activity, checkTitle, checkList,
                    refreshRef[0], true);
            buildChecklist(activity, advCheckTitle, advCheckList,
                    refreshRef[0], false);
            boolean healOn = PayWatch.enabled(activity);
            boolean healAccess =
                    PayWatch.notificationAccessGranted(activity);
            boolean healConn = PayWatch.listenerConnected();
            healStatus.setText(PayHealCore.statusLine(healOn,
                    healAccess, healConn, PayHeal.healing(activity),
                    PayHeal.exhausted(activity)));
            String healLabel = PayHealCore.fixLabel(healOn,
                    healAccess, healConn, PayHeal.healing(activity),
                    PayHeal.exhausted(activity));
            healBtn.setVisibility(healLabel.isEmpty()
                    ? View.GONE : View.VISIBLE);
            if (!healLabel.isEmpty()) healBtn.setText(healLabel);
            refreshQrBlock(activity, wechat);
            refreshQrBlock(activity, alipay);
            String sync = PayWatch.syncStatus(activity);
            syncLine.setText(sync.isEmpty()
                    ? "上传收款码后会自动同步到绑定的网站。"
                    : sync);
            boolean access = PayWatch.notificationAccessGranted(activity);
            boolean on = PayWatch.enabled(activity);
            toggle.setChecked(on);
            status.setText("监听状态：" + (on
                    ? (access ? "监听中，收到到账通知会自动确认订单"
                              : "开关已开，但还没开通知使用权，听不到到账")
                    : "未开启")
                    + "\n" + PayWatch.listenerHeartbeatLine());
            SiteStore.Site site = PayWatch.boundSite(activity);
            siteLine.setText(PayWatch.boundSiteMissing(activity)
                    ? PayWatch.boundSiteMissingLine(activity)
                    : "绑定网站：" + (site == null
                            ? "还没有网站，先上传源码 zip"
                            : site.name));
            String secret = PayWatch.secret(activity);
            secretLine.setText(secret.isEmpty()
                    ? "密钥：还没生成，点「复制密钥」会自动生成"
                    : "密钥（填到商城后台，要一模一样）：\n" + secret);
            // v3.7.0 statistics block: every number from real
            // recorded receipts (today auto-confirmed + channel
            // split, pending-match, callback-failed, anomaly
            // total, waiting) plus live listening status.
            PayQrCore.Today today = PayWatch.todaySummary(activity);
            String listenLine = "监听状态：" + (on
                    ? (access ? "监听中" : "开关已开但没开通知使用权")
                    : "未开启")
                    + "；" + PayWatch.listenerHeartbeatLine();
            todayLine.setText(com.phoneserver.app.core
                    .PayOutboxCore.statsText(today,
                            PayWatch.payStats(activity))
                    + "\n" + listenLine);
            List<String> rec = com.phoneserver.app.core
                    .ListDisplayCore.nonBlank(
                            PayWatch.records(activity));
            records.setText(rec.isEmpty()
                    ? "暂无记录"
                    : String.join("\n",
                            com.phoneserver.app.core.ListDisplayCore
                                    .headVisible(rec,
                                            recordsExpanded[0],
                                            com.phoneserver.app.core
                                                    .ListDisplayCore
                                                    .RECORDS_COLLAPSED,
                                            30)));
            boolean showToggle = com.phoneserver.app.core
                    .ListDisplayCore.needsToggle(rec.size(),
                            com.phoneserver.app.core.ListDisplayCore
                                    .RECORDS_COLLAPSED);
            String outbox = PayWatch.outboxSummaryLine(activity);
            outboxLine.setText(outbox);
            buildWorkbench(activity, workbench, refreshRef[0]);
            outboxLine.setVisibility(outbox.isEmpty()
                    ? View.GONE : View.VISIBLE);
            outboxRetryBtn.setVisibility(
                    PayWatch.hasRetryableFailed(activity)
                            ? View.VISIBLE : View.GONE);
            recordsToggle.setVisibility(
                    showToggle ? View.VISIBLE : View.GONE);
            if (showToggle) {
                recordsToggle.setText(com.phoneserver.app.core
                        .ListDisplayCore.toggleLabel(rec.size(),
                                recordsExpanded[0],
                                com.phoneserver.app.core.ListDisplayCore
                                        .RECORDS_COLLAPSED));
            }
          } catch (Throwable e) {
            try {
                AppState.appendLog(activity,
                        "收款页刷新出错（已拦下）：" + e);
            } catch (Throwable ignored) { }
            UiKit.toast(activity, "收款页刷新时出了点问题，"
                    + "已记在监控→监控记录。关掉再打开试试。");
          }
        };
        refreshRef[0] = refresh;
        checkRefreshBtn.setOnClickListener(v -> {
            syncAsync(activity, refresh);
            refresh.run();
            UiKit.toast(activity, "已重新检查，"
                    + PaySetupCheck.summaryLine(activity));
        });
        recordsToggle.setOnClickListener(v -> {
            recordsExpanded[0] = !recordsExpanded[0];
            refresh.run();
        });
        outboxRetryBtn.setOnClickListener(v -> {
            int n = PayWatch.retryFailedOutbox(activity);
            UiKit.toast(activity, n > 0
                    ? "已重新发送 " + n + " 笔没确认的到账，"
                            + "稍等几秒看记录。"
                    : "没有需要重试的到账。");
            refresh.run();
        });

        wechat.pickBtn.setOnClickListener(v ->
                pickQr(activity, PayQrCore.CHANNEL_WECHAT, refresh));
        alipay.pickBtn.setOnClickListener(v ->
                pickQr(activity, PayQrCore.CHANNEL_ALIPAY, refresh));
        wechat.deleteBtn.setOnClickListener(v ->
                confirmDeleteQr(activity, PayQrCore.CHANNEL_WECHAT, refresh));
        alipay.deleteBtn.setOnClickListener(v ->
                confirmDeleteQr(activity, PayQrCore.CHANNEL_ALIPAY, refresh));

        payeeBtn.setOnClickListener(v -> {
            String name = payeeInput.getText().toString().trim();
            if (name.length() > 30) {
                UiKit.toast(activity,
                        "收款人姓名太长了，请填 30 个字以内的名字。");
                return;
            }
            payeeBtn.setEnabled(false);
            new Thread(() -> {
                String err = null;
                try {
                    PayWatch.setPayee(activity, name);
                } catch (Throwable e) {
                    err = "保存没成功，再点一次试试。";
                }
                final String shownErr = err;
                new Handler(Looper.getMainLooper()).post(() -> {
                    if (activity.isFinishing()
                            || activity.isDestroyed()) return;
                    payeeBtn.setEnabled(true);
                    refresh.run();
                    UiKit.toast(activity, shownErr != null ? shownErr
                            : name.isEmpty()
                            ? "收款人姓名已清空。"
                            : "收款人姓名已保存，" + PayWatch.syncStatus(activity));
                });
            }, "payqr-payee").start();
        });

        toggle.setOnCheckedChangeListener((v, checked) -> {
            PayWatch.setEnabled(activity, checked);
            if (checked) PayWatch.ensureSecret(activity);
            refresh.run();
            if (checked && !PayWatch.notificationAccessGranted(activity)) {
                UiKit.toast(activity,
                        "还要点「开通知使用权」允许读取通知，才能听到到账。");
            }
        });

        accessBtn.setOnClickListener(v -> {
            try {
                activity.startActivity(new Intent(
                        Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
            } catch (Exception e) {
                UiKit.toast(activity,
                        "打不开系统设置，请到手机设置里搜「通知使用权」。");
            }
        });

        siteBtn.setOnClickListener(v -> pickSite(activity, refresh));

        copyBtn.setOnClickListener(v -> {
            String secret = PayWatch.ensureSecret(activity);
            UiKit.toast(activity, UiKit.copyText(activity,
                    "vmq_secret", secret)
                    ? "密钥已复制，去商城后台支付设置里粘贴保存。"
                    : "复制没成功，长按上面的密钥手动复制。");
            refresh.run();
        });

        regenBtn.setOnClickListener(v -> new AlertDialog.Builder(activity)
                .setTitle("重新生成密钥？")
                .setMessage("旧密钥立刻失效，商城后台也要换成新密钥，"
                        + "否则自动确认会失败。")
                .setPositiveButton("重新生成", (d, w) -> {
                    PayWatch.regenerateSecret(activity);
                    refresh.run();
                    UiKit.toast(activity,
                            "新密钥已生成，记得同步改商城后台。");
                })
                .setNegativeButton("取消", null)
                .show());

        testBtn.setOnClickListener(v ->
                runTestCallback(activity, testBtn, refresh));

        batteryBtn.setOnClickListener(v -> {
            try {
                Intent i = new Intent(
                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:" + activity.getPackageName()));
                activity.startActivity(i);
            } catch (Exception e) {
                UiKit.toast(activity, "请到手机设置里把本 APP "
                        + "设为允许后台运行/不限制电池。");
            }
        });

        healBtn.setOnClickListener(v -> PayHeal.autoFix(activity,
                refresh, false));
        // 高级设置 fold: collapsed by default, every open.
        Button advancedHead = UiKit.smallButton(activity,
                "▸ 高级设置（旧说明和复杂设置，一般不用动）");
        advancedHead.setSingleLine(false);
        advancedHead.setGravity(
                Gravity.START | Gravity.CENTER_VERTICAL);
        advancedHead.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        advanced.setVisibility(View.GONE);
        advancedHead.setOnClickListener(v -> {
            boolean now = advanced.getVisibility() != View.VISIBLE;
            advanced.setVisibility(now ? View.VISIBLE : View.GONE);
            advancedHead.setText(now
                    ? "▾ 高级设置（旧说明和复杂设置，一般不用动）"
                    : "▸ 高级设置（旧说明和复杂设置，一般不用动）");
        });
        root.addView(advancedHead);
        root.addView(advanced);
        refresh.run();
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle("收款中心（上传收款码·自动确认）")
                .setView(scroll)
                .setPositiveButton("完成", null)
                .create();
        // Returning from system settings: refresh access state.
        dialog.setOnShowListener(d -> refresh.run());
        dialog.show();
        // Self-heal the site copies (site re-uploaded, binding
        // changed elsewhere, ...). No-op write when nothing was
        // ever uploaded here, so shop-admin codes stay untouched.
        syncAsync(activity, refresh);
    }


    /**
     * v3.6.0 待人工处理工作台: every unmatched / ambiguous /
     * late / failed receipt gets its own block - what happened,
     * candidate orders when the shop knows them, the audit
     * trail, and 选订单确认 / 驳回 / 重发 actions. Nothing here
     * auto-confirms: a human picks, the shop verifies amount +
     * order state, and every action leaves a record.
     */
    private static void buildWorkbench(Activity activity,
                                       LinearLayout box,
                                       Runnable refresh) {
        box.removeAllViews();
        java.util.List<PayOutboxCore.Event> events =
                PayWatch.manualEvents(activity);
        if (events.isEmpty()) return;
        TextView title = UiKit.label(activity,
                "待人工处理（" + events.size() + " 笔）",
                14, true, UiKit.textPrimary(activity));
        title.setPadding(0, UiKit.dp(activity, 12), 0, 0);
        box.addView(title);
        TextView hint = UiKit.label(activity,
                "下面每一笔都是钱已到账、但没自动确认的。"
                + "核对无误后选订单确认；不是订单的钱就驳回；"
                + "订单刚建好/刚改好可点重发让商城重新匹配。"
                + "每一步都会留记录。",
                12.5f, false, UiKit.textMuted(activity));
        box.addView(hint);
        for (PayOutboxCore.Event e : events) {
            TextView line = UiKit.label(activity,
                    PayWatch.manualLine(e), 13, false,
                    UiKit.textPrimary(activity));
            line.setPadding(0, UiKit.dp(activity, 10), 0, 0);
            box.addView(line);
            java.util.List<String> audit = PayWatch.auditLines(e);
            if (!audit.isEmpty()) {
                TextView auditView = UiKit.label(activity,
                        "处理记录：\n" + String.join("\n", audit),
                        12, false, UiKit.textMuted(activity));
                box.addView(auditView);
            }
            LinearLayout row = UiKit.row(activity);
            Button confirmBtn = UiKit.smallButton(activity,
                    "选订单确认");
            Button rejectBtn = UiKit.smallButton(activity, "驳回");
            Button resendBtn = UiKit.smallButton(activity, "重发");
            row.addView(confirmBtn);
            row.addView(rejectBtn);
            row.addView(resendBtn);
            box.addView(row);
            final String eventId = e.id;
            confirmBtn.setOnClickListener(v ->
                    pickOrderToConfirm(activity, e, refresh));
            rejectBtn.setOnClickListener(v ->
                    new AlertDialog.Builder(activity)
                            .setTitle("驳回这笔到账？")
                            .setMessage(PayWatch.manualLine(e)
                                    + "\n\n驳回后不会确认任何订单，"
                                    + "这笔从待处理里清掉并留记录。"
                                    + "确定这不是要确认的订单款再驳回。")
                            .setPositiveButton("确定驳回", (d, w) ->
                                    runManualAction(activity, eventId,
                                            false, "", refresh))
                            .setNegativeButton("取消", null)
                            .show());
            resendBtn.setOnClickListener(v -> {
                boolean done = PayWatch.resendEvent(activity, eventId);
                UiKit.toast(activity, done
                        ? "已重发，商城会重新匹配，稍等几秒看记录。"
                        : "这笔已经处理过了，刷新看看。");
                if (refresh != null) refresh.run();
            });
        }
    }

    private static void pickOrderToConfirm(
            Activity activity, PayOutboxCore.Event e,
            Runnable refresh) {
        java.util.List<String> candidates =
                new java.util.ArrayList<>();
        if (e.candidates != null && !e.candidates.isEmpty()) {
            for (String c : e.candidates.split(",")) {
                if (!c.trim().isEmpty()) candidates.add(c.trim());
            }
        }
        if (!candidates.isEmpty()) {
            String[] names = new String[candidates.size() + 1];
            for (int i = 0; i < candidates.size(); i++) {
                names[i] = "订单 " + candidates.get(i);
            }
            names[candidates.size()] = "填其他订单号…";
            new AlertDialog.Builder(activity)
                    .setTitle("确认到哪个订单？（"
                            + e.channelLabel() + " ¥"
                            + e.amountYuan() + "）")
                    .setItems(names, (d, which) -> {
                        if (which < candidates.size()) {
                            confirmPicked(activity, e,
                                    candidates.get(which), refresh);
                        } else {
                            typeOrderToConfirm(activity, e, refresh);
                        }
                    })
                    .setNegativeButton("取消", null)
                    .show();
        } else {
            typeOrderToConfirm(activity, e, refresh);
        }
    }

    private static void typeOrderToConfirm(
            Activity activity, PayOutboxCore.Event e,
            Runnable refresh) {
        EditText input = new EditText(activity);
        input.setHint("订单号（在商城后台订单列表里看）");
        input.setSingleLine(true);
        UiKit.styleInput(activity, input);
        new AlertDialog.Builder(activity)
                .setTitle("选订单确认（" + e.channelLabel()
                        + " ¥" + e.amountYuan() + "）")
                .setMessage("填这笔钱对应的订单号。商城会核对金额，"
                        + "对不上会拦下，不会乱发卡。")
                .setView(input)
                .setPositiveButton("确认到这个订单", (d, w) -> {
                    String orderNo = input.getText().toString().trim();
                    if (orderNo.isEmpty()) {
                        UiKit.toast(activity, "先填订单号。");
                        return;
                    }
                    confirmPicked(activity, e, orderNo, refresh);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private static void confirmPicked(Activity activity,
                                      PayOutboxCore.Event e,
                                      String orderNo,
                                      Runnable refresh) {
        new AlertDialog.Builder(activity)
                .setTitle("确认这笔到账？")
                .setMessage(e.channelLabel() + " ¥" + e.amountYuan()
                        + " 确认到订单 " + orderNo
                        + "，商城会立刻发卡/入账。核对无误再点确认。")
                .setPositiveButton("确定确认", (d, w) ->
                        runManualAction(activity, e.id, true,
                                orderNo, refresh))
                .setNegativeButton("取消", null)
                .show();
    }

    private static void runManualAction(Activity activity,
                                        String eventId,
                                        boolean confirm,
                                        String orderNo,
                                        Runnable refresh) {
        new Thread(() -> {
            String result;
            try {
                result = PayWatch.manualAction(activity, eventId,
                        confirm, orderNo);
            } catch (Throwable ex) {
                result = "处理没成功，这笔还留在待处理里，再试一次。";
            }
            final String shown = result;
            new Handler(Looper.getMainLooper()).post(() -> {
                if (activity.isFinishing()
                        || activity.isDestroyed()) return;
                UiKit.toast(activity, shown);
                if (refresh != null) refresh.run();
            });
        }, "paywatch-manual").start();
    }

    private static TextView sectionTitle(Activity activity, String text) {
        TextView tv = UiKit.label(activity, text, 15, true,
                UiKit.textPrimary(activity));
        tv.setPadding(0, UiKit.dp(activity, 16), 0, UiKit.dp(activity, 2));
        return tv;
    }

    private static QrBlock qrBlock(Activity activity, LinearLayout root,
                                   String channel) {
        String label = PayQrCore.channelLabel(channel);
        QrBlock block = new QrBlock(channel);
        TextView title = UiKit.label(activity, label + "收款码",
                14, true, UiKit.textPrimary(activity));
        title.setPadding(0, UiKit.dp(activity, 10), 0, 0);
        root.addView(title);
        block.preview = new ImageView(activity);
        block.preview.setAdjustViewBounds(true);
        block.preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
        // White backing: a QR code must stay scannable-looking in
        // dark mode too.
        block.preview.setBackgroundColor(Color.WHITE);
        int p = UiKit.dp(activity, 8);
        block.preview.setPadding(p, p, p, p);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                UiKit.dp(activity, 168), UiKit.dp(activity, 168));
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        lp.topMargin = UiKit.dp(activity, 8);
        block.preview.setLayoutParams(lp);
        block.preview.setVisibility(View.GONE);
        root.addView(block.preview);
        block.status = UiKit.label(activity, "", 13, false,
                UiKit.textMuted(activity));
        block.status.setPadding(0, UiKit.dp(activity, 6), 0, 0);
        root.addView(block.status);
        LinearLayout row = UiKit.row(activity);
        block.pickBtn = UiKit.smallButton(activity, "上传" + label + "收款码");
        block.deleteBtn = UiKit.smallButton(activity, "删除");
        row.addView(block.pickBtn);
        row.addView(block.deleteBtn);
        root.addView(row);
        return block;
    }

    private static void refreshQrBlock(Activity activity, QrBlock block) {
        String label = PayQrCore.channelLabel(block.channel);
        File f = PayWatch.qrFile(activity, block.channel);
        if (f == null) {
            block.preview.setImageBitmap(null);
            block.preview.setVisibility(View.GONE);
            block.status.setText("还没上传" + label + "收款码，"
                    + "顾客用" + label + "付款时看不到码。");
            block.pickBtn.setText("上传" + label + "收款码");
            block.deleteBtn.setEnabled(false);
            return;
        }
        Bitmap bmp = decodeSampled(f, 512);
        if (bmp != null) {
            block.preview.setImageBitmap(bmp);
            block.preview.setVisibility(View.VISIBLE);
        } else {
            block.preview.setVisibility(View.GONE);
        }
        block.status.setText("已上传" + label + "收款码，"
                + "顾客付款时会显示这张图。");
        block.pickBtn.setText("更换" + label + "收款码");
        block.deleteBtn.setEnabled(true);
    }

    /** Down-sampled preview decode; the stored original is untouched. */
    private static Bitmap decodeSampled(File f, int maxPx) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), bounds);
            int sample = 1;
            while (bounds.outWidth / (sample * 2) >= maxPx
                    || bounds.outHeight / (sample * 2) >= maxPx) {
                sample *= 2;
            }
            BitmapFactory.Options opt = new BitmapFactory.Options();
            opt.inSampleSize = sample;
            return BitmapFactory.decodeFile(f.getAbsolutePath(), opt);
        } catch (Exception e) {
            return null;
        }
    }

    private static void pickQr(Activity activity, String channel,
                               Runnable refresh) {
        pendingChannel = channel;
        pendingRefresh = refresh;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("image/*");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        int code = PayQrCore.CHANNEL_ALIPAY.equals(channel)
                ? REQ_PICK_ALIPAY_QR : REQ_PICK_WECHAT_QR;
        try {
            activity.startActivityForResult(intent, code);
        } catch (Throwable e) {
            pendingChannel = null;
            pendingRefresh = null;
            UiKit.toast(activity,
                    "打不开相册选择，请先把收款码图片存到相册再试。");
        }
    }

    private static void confirmDeleteQr(Activity activity, String channel,
                                        Runnable refresh) {
        String label = PayQrCore.channelLabel(channel);
        new AlertDialog.Builder(activity)
                .setTitle("删除" + label + "收款码？")
                .setMessage("删掉后顾客用" + label
                        + "付款时就看不到这个码了，网站上同步的图也会删掉。")
                .setPositiveButton("删除", (d, w) -> new Thread(() -> {
                    String err = null;
                    try {
                        PayWatch.deleteQr(activity, channel);
                    } catch (Throwable e) {
                        err = "删除没成功，再点一次试试。";
                    }
                    final String shownErr = err;
                    new Handler(Looper.getMainLooper()).post(() -> {
                        if (activity.isFinishing()
                                || activity.isDestroyed()) return;
                        refresh.run();
                        UiKit.toast(activity, shownErr != null ? shownErr
                                : label + "收款码已删除，"
                                + PayWatch.syncStatus(activity));
                    });
                }, "payqr-delete").start())
                .setNegativeButton("取消", null)
                .show();
    }

    /** Re-sync QR copies to the bound site, then repaint. */
    private static void syncAsync(Activity activity, Runnable refresh) {
        new Thread(() -> {
            try {
                PayWatch.syncToBoundSite(activity);
            } catch (Throwable e) {
                try {
                    AppState.appendLog(activity,
                            "收款码同步出错（已拦下）：" + e);
                } catch (Throwable ignored) { }
            }
            new Handler(Looper.getMainLooper()).post(() -> {
                if (!activity.isFinishing()
                        && !activity.isDestroyed()
                        && refresh != null) refresh.run();
            });
        }, "payqr-sync").start();
    }

    private static void pickSite(Activity activity, Runnable refresh) {
        List<SiteStore.Site> sites = PayWatch.store(activity).listSites();
        if (sites.isEmpty()) {
            UiKit.toast(activity, "还没有网站，先上传源码 zip。");
            return;
        }
        String[] names = new String[sites.size()];
        int checked = -1;
        String boundId = PayWatch.boundSiteId(activity);
        for (int i = 0; i < sites.size(); i++) {
            names[i] = sites.get(i).name;
            if (sites.get(i).id.equals(boundId)) checked = i;
        }
        new AlertDialog.Builder(activity)
                .setTitle("选择绑定网站（收款码同步到哪个商城、到账确认哪个商城的订单）")
                .setSingleChoiceItems(names, checked, (d, which) -> {
                    PayWatch.setBoundSiteId(activity, sites.get(which).id);
                    d.dismiss();
                    refresh.run();
                    // Binding changed: push the QR codes to the new site.
                    syncAsync(activity, refresh);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** One-line status for cards that link into this dialog.
     *  v2.10: driven by the real setup checklist, so the workbench
     *  says exactly how many items are still missing. */
    public static String summary(Context ctx) {
        boolean[] done = PaySetupCheck.doneStates(ctx);
        boolean[] skipped = PaySetupCheck.skippedStates(ctx);
        String line = PaySetupCore.summaryLine(done, skipped);
        if (PaySetupCore.allDone(done, skipped)
                && PaySetupCore.anyChannelReady(done, skipped)) {
            PayQrCore.Today today = PayWatch.todaySummary(ctx);
            line += "今日自动确认 " + today.count + " 笔 ¥"
                    + today.amountYuan() + "。";
        }
        return line;
    }

    // ---- v2.10 收款开通检查 rows ----

    private static void showTextDialog(Activity activity, String title,
                                       String body) {
        new AlertDialog.Builder(activity)
                .setTitle(title)
                .setMessage(body)
                .setPositiveButton("知道了", null)
                .show();
    }

    /**
     * v4.1.4: essentialOnly=true renders just the steps only
     * the user can do (still missing); false renders the old
     * full detail under 高级设置.
     */
    private static void buildChecklist(Activity activity,
                                       TextView checkTitle,
                                       LinearLayout checkList,
                                       Runnable refresh,
                                       boolean essentialOnly) {
        boolean[] done = PaySetupCheck.doneStates(activity);
        boolean[] skipped = PaySetupCheck.skippedStates(activity);
        if (essentialOnly) {
            checkTitle.setText(PayHealCore.essentialTitle(
                    PayHealCore.remainingEssentialSteps(
                            done, skipped)));
        } else {
            checkTitle.setText(PaySetupCore.cardTitle(done, skipped)
                    + "（" + PaySetupCore.progressText(done, skipped)
                    + "）");
        }
        checkList.removeAllViews();
        int rendered = 0;
        for (PaySetupCore.Item item : PaySetupCore.Item.values()) {
            boolean essential = PayHealCore.tierOf(item)
                    == PayHealCore.Tier.ESSENTIAL;
            if (essentialOnly != essential) continue;
            if (essentialOnly && PaySetupCore.isSettled(
                    done, skipped, item)) {
                continue; // done steps are not homework
            }
            rendered++;
            boolean ok = done[item.ordinal()];
            boolean skip = !ok && skipped[item.ordinal()];
            String mark = ok ? "✓ " : skip ? "— " : "× ";
            String suffix = ok ? "（已开好）"
                    : skip ? "（已跳过：我不用这个）" : "";
            TextView line = UiKit.label(activity,
                    mark + item.title + suffix
                            + (ok || skip ? "" : "\n" + item.why),
                    13.5f, false,
                    ok || skip ? UiKit.textMuted(activity)
                            : UiKit.textPrimary(activity));
            line.setPadding(0, UiKit.dp(activity, 8), 0, 0);
            checkList.addView(line);
            if (ok) continue;
            LinearLayout row = UiKit.row(activity);
            if (skip) {
                Button undo = UiKit.smallButton(activity, "恢复使用");
                undo.setOnClickListener(v -> {
                    PayWatch.setSetupSkipped(activity, item.name(), false);
                    if (refresh != null) refresh.run();
                });
                row.addView(undo);
                checkList.addView(row);
                continue;
            }
            Button go = UiKit.smallButton(activity, item.actionLabel);
            go.setOnClickListener(v ->
                    checkAction(activity, item, refresh));
            row.addView(go);
            if (item == PaySetupCore.Item.WECHAT_NOTICE
                    || item == PaySetupCore.Item.ALIPAY_NOTICE) {
                boolean wechat =
                        item == PaySetupCore.Item.WECHAT_NOTICE;
                Button stepsBtn = UiKit.smallButton(activity, "看步骤");
                stepsBtn.setOnClickListener(v -> showTextDialog(activity,
                        wechat ? "微信里打开收款到账通知"
                                : "支付宝里打开收款到账通知",
                        wechat ? PaySetupCore.WECHAT_STEPS
                                : PaySetupCore.ALIPAY_STEPS));
                row.addView(stepsBtn);
                Button doneBtn = UiKit.smallButton(activity, "我开好了");
                doneBtn.setOnClickListener(v -> {
                    PayWatch.setSetupManualDone(activity,
                            wechat ? "wechat_notice" : "alipay_notice",
                            true);
                    if (refresh != null) refresh.run();
                });
                row.addView(doneBtn);
            }
            if (item == PaySetupCore.Item.AUTOSTART) {
                Button doneBtn = UiKit.smallButton(activity, "我开好了");
                doneBtn.setOnClickListener(v -> {
                    AppState.prefs(activity).edit()
                            .putBoolean("setup_autostart_done", true)
                            .apply();
                    if (refresh != null) refresh.run();
                });
                row.addView(doneBtn);
            }
            if (item.skippable) {
                Button skipBtn = UiKit.smallButton(activity, "我不用这个");
                skipBtn.setOnClickListener(v -> {
                    PayWatch.setSetupSkipped(activity, item.name(), true);
                    if (refresh != null) refresh.run();
                });
                row.addView(skipBtn);
            }
            checkList.addView(row);
        }
        if (essentialOnly && rendered == 0) {
            TextView okLine = UiKit.label(activity,
                    "✓ 必要步骤都开好了，不用再管。",
                    13.5f, false, UiKit.textMuted(activity));
            okLine.setPadding(0, UiKit.dp(activity, 8), 0, 0);
            checkList.addView(okLine);
        }
    }

    /** One tap on a checklist item goes straight to that setting. */
    private static void checkAction(Activity activity,
                                    PaySetupCore.Item item,
                                    Runnable refresh) {
        try {
            switch (item) {
                case QR_WECHAT:
                    pickQr(activity, PayQrCore.CHANNEL_WECHAT, refresh);
                    return;
                case QR_ALIPAY:
                    pickQr(activity, PayQrCore.CHANNEL_ALIPAY, refresh);
                    return;
                case LISTENER_ACCESS:
                    activity.startActivity(new Intent(
                            Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
                    UiKit.toast(activity, "找到「手机服务器」，"
                            + "打开它的通知使用权，回来点「刷新检查」。");
                    return;
                case LISTENER_ON:
                    PayWatch.setEnabled(activity, true);
                    PayWatch.ensureSecret(activity);
                    UiKit.toast(activity, PayWatch
                            .notificationAccessGranted(activity)
                            ? "收款监听已打开。"
                            : "开关已开，还要开上面的「通知使用权」"
                                    + "才能听到到账。");
                    if (refresh != null) refresh.run();
                    return;
                case BIND_SITE:
                    pickSite(activity, refresh);
                    return;
                case SECRET_TESTED:
                    runTestCallback(activity, null, refresh);
                    return;
                case WECHAT_NOTICE:
                    openExternalApp(activity, "com.tencent.mm", "微信",
                            PaySetupCore.WECHAT_STEPS);
                    return;
                case ALIPAY_NOTICE:
                    openExternalApp(activity,
                            "com.eg.android.AlipayGphone", "支付宝",
                            PaySetupCore.ALIPAY_STEPS);
                    return;
                case APP_NOTIFICATION:
                    activity.startActivity(new Intent(
                            Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE,
                                    activity.getPackageName()));
                    return;
                case BATTERY:
                    activity.startActivity(new Intent(
                            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            Uri.parse("package:"
                                    + activity.getPackageName())));
                    return;
                case AUTOSTART:
                    openAutostartSettings(activity);
                    return;
                case SERVER_RUNNING:
                    if (PayWatch.boundSite(activity) == null) {
                        UiKit.toast(activity,
                                "还没有网站，先上传商城源码 zip。");
                        return;
                    }
                    ServerService.start(activity);
                    UiKit.toast(activity, "正在启动网站，稍等几秒"
                            + "再点「刷新检查」。");
                    return;
                case PUBLIC_URL:
                    if (!ServerService.isRunning()) {
                        ServerService.start(activity);
                        UiKit.toast(activity, "先启动网站，"
                                + "再点一次「去生成」开别人能打开的网址。");
                        return;
                    }
                    ServerService.tunnelOn(activity);
                    UiKit.toast(activity, "正在生成别人能打开的网址，"
                            + "稍等几秒再点「刷新检查」。");
                    return;
                default:
                    return;
            }
        } catch (Exception e) {
            AppState.appendLog(activity, "收款开通跳转失败：" + e);
            UiKit.toast(activity,
                    "打不开这个设置，请到手机设置里手动找，"
                            + "开好后回来点「刷新检查」。");
        }
    }

    private static void openExternalApp(Activity activity, String pkg,
                                        String label, String steps) {
        Intent launch = activity.getPackageManager()
                .getLaunchIntentForPackage(pkg);
        if (launch == null) {
            new AlertDialog.Builder(activity)
                    .setTitle("这台手机没装" + label)
                    .setMessage("收款监听要靠这台手机收到" + label
                            + "到账通知，所以" + label
                            + "要装在这台手机上并登录收款账号。\n\n"
                            + steps)
                    .setPositiveButton("知道了", null)
                    .show();
            return;
        }
        activity.startActivity(launch);
        UiKit.toast(activity, "按步骤打开" + label
                + "收款到账通知，开好回来点「我开好了」。");
    }

    private static void openAutostartSettings(Activity activity) {
        String[][] targets = {
                {"com.vivo.permissionmanager",
                 "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"},
                {"com.iqoo.secure",
                 "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"},
                {"com.miui.securitycenter",
                 "com.miui.permcenter.autostart.AutoStartManagementActivity"},
                {"com.huawei.systemmanager",
                 "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"},
                {"com.coloros.safecenter",
                 "com.coloros.safecenter.permission.startup.StartupAppListActivity"},
        };
        for (String[] t : targets) {
            try {
                Intent i = new Intent();
                i.setClassName(t[0], t[1]);
                activity.startActivity(i);
                UiKit.toast(activity, "找到「手机服务器」，"
                        + "打开自启动和后台弹出，开好回来点「我开好了」。");
                return;
            } catch (Exception ignored) { }
        }
        activity.startActivity(new Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + activity.getPackageName())));
        UiKit.toast(activity, "在应用信息里打开自启动、后台弹出，"
                + "开好回来点「我开好了」。");
    }

    /** Shared by the checklist item and the test button below. */
    private static void runTestCallback(Activity activity, Button btn,
                                        Runnable refresh) {
        if (btn != null) {
            btn.setEnabled(false);
            btn.setText("测试中…");
        } else {
            UiKit.toast(activity, "正在测试，商城收到会告诉你…");
        }
        new Thread(() -> {
            String result;
            try {
                result = PayWatch.testCallback(activity);
            } catch (Throwable e) {
                result = "测试没完成：网络或商城没响应。"
                        + "确认网站正在运行，再点一次测试。";
                try {
                    AppState.appendLog(activity,
                            "测试回调出错（已拦下）：" + e);
                } catch (Throwable ignored) { }
            }
            final String shown = result;
            new Handler(Looper.getMainLooper()).post(() -> {
                if (activity.isFinishing()
                        || activity.isDestroyed()) return;
                if (btn != null) {
                    btn.setEnabled(true);
                    btn.setText("测试回调");
                }
                if (refresh != null) refresh.run();
                if (activity.isFinishing()
                        || activity.isDestroyed()) return;
                new AlertDialog.Builder(activity)
                        .setTitle("测试回调结果")
                        .setMessage(shown)
                        .setPositiveButton("知道了", null)
                        .show();
            });
        }, "paywatch-test").start();
    }
}
