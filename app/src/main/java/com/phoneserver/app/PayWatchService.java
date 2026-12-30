package com.phoneserver.app;

import android.app.Notification;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import com.phoneserver.app.core.PayWatchCore;

/**
 * V免签收款监听 (v2.5.8): hears WeChat / Alipay collection
 * notifications on this phone and hands parsed receipts to the
 * persistent outbox ({@link PayWatch#enqueueReceipt}), which
 * delivers the signed callback with durable retries. Only the
 * two payment apps are looked at, only while the user has the
 * switch on, and nothing leaves the phone except the signed
 * callback to the local site.
 */
public final class PayWatchService extends NotificationListenerService {

    @Override
    public void onListenerConnected() {
        // Also flushes the outbox: receipts persisted while the
        // listener was disconnected get delivered now.
        PayWatch.noteListenerConnected(this);
        // v5.1.1: a receipt posted while the listener was dead
        // (vivo kills it in background) never fired
        // onNotificationPosted. Scan still-active notifications
        // and enqueue any missed receipt; event ids dedupe.
        try {
            StatusBarNotification[] active =
                    getActiveNotifications();
            if (active != null) {
                for (StatusBarNotification sbn : active) {
                    onNotificationPosted(sbn);
                }
            }
        } catch (Throwable ignored) { }
    }

    @Override
    public void onListenerDisconnected() {
        PayWatch.noteListenerDisconnected();
        // v4.1.4: heal instead of staying deaf until the user
        // toggles notification access off and on. Immediate
        // rebind first, then backoff retries, component toggle,
        // slow background retry (PayHeal / PayHealCore).
        try { PayHeal.ensureConnected(this, "监听断开"); }
        catch (Throwable ignored) { }
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        try {
            if (sbn == null || !PayWatch.enabled(this)) return;
            String pkg = sbn.getPackageName();
            if (!PayWatchCore.PKG_WECHAT.equals(pkg)
                    && !PayWatchCore.PKG_ALIPAY.equals(pkg)) {
                return;
            }
            PayWatch.noteHeard(this, pkg);
            Notification n = sbn.getNotification();
            if (n == null || n.extras == null) return;
            // Group-summary notifications repeat the children's
            // text; acting on one would double-count a payment.
            // Event-level dedupe handles re-posts of the same
            // notification, summaries are a different event.
            if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) {
                return;
            }
            Bundle ex = n.extras;
            String title = charSeq(ex.getCharSequence(Notification.EXTRA_TITLE));
            StringBuilder text = new StringBuilder();
            text.append(charSeq(ex.getCharSequence(Notification.EXTRA_TEXT)));
            String big = charSeq(ex.getCharSequence(Notification.EXTRA_BIG_TEXT));
            if (!big.isEmpty() && !text.toString().contains(big)) {
                text.append(' ').append(big);
            }
            String sub = charSeq(ex.getCharSequence(Notification.EXTRA_SUB_TEXT));
            if (!sub.isEmpty()) text.append(' ').append(sub);
            // v5.1.1: amount sometimes only in big title / info /
            // ticker on some ROMs.
            String bt = charSeq(ex.getCharSequence(
                    Notification.EXTRA_TITLE_BIG));
            if (!bt.isEmpty()) text.append(' ').append(bt);
            String info = charSeq(ex.getCharSequence(
                    Notification.EXTRA_INFO_TEXT));
            if (!info.isEmpty()) text.append(' ').append(info);
            if (n.tickerText != null) {
                text.append(' ').append(n.tickerText);
            }
            CharSequence[] lines =
                    ex.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
            if (lines != null) {
                for (CharSequence l : lines) {
                    if (l != null) text.append(' ').append(l);
                }
            }
            // v5.4.1: diagnose instead of silently dropping, so
            // the page can say why nothing was detected. Ordinary
            // chat is heard-but-not-arrival, not a parse failure.
            PayWatchCore.Diagnosis diag =
                    PayWatchCore.diagnose(pkg, title, text.toString());
            if (!diag.ok()) {
                if (!diag.ordinary()) {
                    PayWatch.noteParseFail(this, pkg, diag.reason);
                }
                return;
            }
            PayWatchCore.Receipt receipt = diag.receipt;
            PayWatch.noteParsed(this, receipt);
            // Persist first, deliver async: the event id derives
            // from this notification's key + post time, so a
            // system re-post is the same event while a second
            // real payment of the same amount is a new one.
            try {
                PayWatch.enqueueReceipt(this, receipt,
                        sbn.getPostTime(), sbn.getKey());
            } catch (Throwable e) {
                // Arrival handling must never kill the process
                // (and the site with it).
                try {
                    AppState.appendLog(this,
                            "到账处理出错（已拦下，订单可在"
                                    + "商城后台手动确认）：" + e);
                } catch (Throwable ignored) { }
            }
        } catch (Exception ignored) {
            // A listener must never crash the system notification path.
        }
    }

    private static String charSeq(CharSequence cs) {
        return cs == null ? "" : cs.toString();
    }
}
