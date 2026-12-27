package com.phoneserver.app;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;

import com.phoneserver.app.core.ErrorCore;

import java.io.File;
import java.util.List;

/**
 * v2.10.4: the ONE safe way to share a file or text out of the app
 * (move pack to WeChat, whole-site backup, site URL...).
 *
 * Why this exists -- the user's "打包发给微信好友这类的全是闪退":
 * the old call sites each hand-built an ACTION_SEND intent and put
 * FLAG_GRANT_READ_URI_PERMISSION + ClipData only on the INNER
 * intent. Intent.createChooser wraps it, and on several OEM
 * builds (vivo OriginOS included) the grant does not reliably
 * propagate through the chooser to the app the user picks, so
 * WeChat gets a content:// URI it has no permission to open and
 * the share dies / bounces straight back, looking exactly like a
 * crash. The fix is belt and braces:
 *   1. grant flag + ClipData on BOTH the send intent and the
 *      chooser intent;
 *   2. explicit grantUriPermission() to every package that can
 *      handle the send intent, so whichever the user picks
 *      (WeChat included) already holds read access;
 *   3. validate the file first (exists, non-empty) and fail with
 *      plain Chinese + the save-to-Downloads fallback instead of
 *      handing a dead URI to another app;
 *   4. catch Throwable around startActivity -- a share must never
 *      take the whole app down.
 */
public final class ShareKit {

    private ShareKit() { }

    /**
     * Share a file that lives under BackupFileProvider's roots
     * (cache/backup-share/ or files/backups/). Returns true when
     * the system chooser was shown.
     */
    public static boolean shareFile(Activity activity, File file,
                                    String mime, String chooserTitle) {
        try {
            if (activity == null || activity.isFinishing()
                    || activity.isDestroyed()) {
                return false;
            }
            if (file == null || !file.isFile() || file.length() == 0) {
                UiKit.toast(activity, "要发的文件没打包好（文件不存在"
                        + "或者大小为 0）。重新打包一次；还不行就选"
                        + "「保存到手机「下载」」，再从文件管理里发。");
                return false;
            }
            Uri uri = BackupFileProvider.uriFor(file);
            Intent share = new Intent(Intent.ACTION_SEND);
            share.setType(mime == null || mime.isEmpty()
                    ? "application/octet-stream" : mime);
            share.putExtra(Intent.EXTRA_STREAM, uri);
            share.putExtra(Intent.EXTRA_SUBJECT, file.getName());
            ClipData clip = ClipData.newUri(
                    activity.getContentResolver(), file.getName(), uri);
            share.setClipData(clip);
            share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);

            grantToHandlers(activity, share, uri);

            Intent chooser = Intent.createChooser(share, chooserTitle);
            chooser.setClipData(clip);
            chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            activity.startActivity(chooser);
            return true;
        } catch (Throwable e) {
            try {
                AppState.appendLog(activity, "分享文件没打开（已拦下）："
                        + e);
            } catch (Throwable ignored) { }
            UiKit.toast(activity, ErrorCore.plain("没能打开分享", e)
                    + "。可以先「保存到手机「下载」」，"
                    + "再打开微信从文件里选它发送。");
            return false;
        }
    }

    /** Share plain text (site URL). Same never-crash contract. */
    public static boolean shareText(Activity activity, String text,
                                    String chooserTitle) {
        try {
            if (activity == null || activity.isFinishing()
                    || activity.isDestroyed()) {
                return false;
            }
            if (text == null || text.isEmpty()) {
                UiKit.toast(activity, "还没有可分享的内容。");
                return false;
            }
            Intent share = new Intent(Intent.ACTION_SEND);
            share.setType("text/plain");
            share.putExtra(Intent.EXTRA_TEXT, text);
            activity.startActivity(
                    Intent.createChooser(share, chooserTitle));
            return true;
        } catch (Throwable e) {
            UiKit.toast(activity, ErrorCore.plain("没能打开分享", e)
                    + "。点「复制网址」，自己粘贴发送也一样。");
            return false;
        }
    }

    /**
     * Pre-grant read access to every app that can receive this
     * send intent. Chooser flag propagation is unreliable on some
     * OEM builds; an explicit per-package grant is not.
     */
    private static void grantToHandlers(Activity activity,
                                        Intent share, Uri uri) {
        try {
            PackageManager pm = activity.getPackageManager();
            List<ResolveInfo> handlers = pm.queryIntentActivities(
                    share, PackageManager.MATCH_DEFAULT_ONLY);
            if (handlers == null) return;
            for (ResolveInfo info : handlers) {
                try {
                    if (info.activityInfo != null
                            && info.activityInfo.packageName != null) {
                        activity.grantUriPermission(
                                info.activityInfo.packageName, uri,
                                Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    }
                } catch (Throwable ignored) { }
            }
        } catch (Throwable ignored) {
            // The chooser flags above are the fallback path.
        }
    }
}
