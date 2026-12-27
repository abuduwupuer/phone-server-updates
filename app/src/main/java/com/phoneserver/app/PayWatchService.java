package com.phoneserver.app;

import android.app.Notification;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import com.phoneserver.app.core.PayWatchCore;

/**
 * V免签收款监听 (v2.5.8): hears WeChat / Alipay collection
 * notifications on this phone and hands parsed receipts to
 * {@link PayWatch#dispatch}. Only the two payment apps are looked
 * at, only while the user has the switch on, and nothing leaves
 * the phone except the signed callback to the local site.
 */
public final class PayWatchService extends NotificationListenerService {

    @Override
    public void onListenerConnected() {
        PayWatch.noteListenerConnected();
    }

    @Override
    public void onListenerDisconnected() {
        PayWatch.noteListenerDisconnected();
        // Ask the system to rebind instead of staying deaf until
        // the user toggles notification access off and on.
        try {
            requestRebind(new android.content.ComponentName(
                    this, PayWatchService.class));
        } catch (Exception ignored) { }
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
            PayWatch.noteHeard(pkg);
            Notification n = sbn.getNotification();
            if (n == null || n.extras == null) return;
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
            CharSequence[] lines =
                    ex.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
            if (lines != null) {
                for (CharSequence l : lines) {
                    if (l != null) text.append(' ').append(l);
                }
            }
            PayWatchCore.Receipt receipt =
                    PayWatchCore.parse(pkg, title, text.toString());
            if (receipt == null) return;
            // Callback does network IO with retries: off the binder
            // thread, and never block notification delivery.
            new Thread(() -> {
                try {
                    PayWatch.dispatch(this, receipt);
                } catch (Throwable e) {
                    // Arrival handling must never kill the
                    // process (and the site with it).
                    try {
                        AppState.appendLog(this,
                                "到账处理出错（已拦下，订单可在"
                                        + "商城后台手动确认）：" + e);
                    } catch (Throwable ignored) { }
                }
            }, "paywatch-callback").start();
        } catch (Exception ignored) {
            // A listener must never crash the system notification path.
        }
    }

    private static String charSeq(CharSequence cs) {
        return cs == null ? "" : cs.toString();
    }
}
