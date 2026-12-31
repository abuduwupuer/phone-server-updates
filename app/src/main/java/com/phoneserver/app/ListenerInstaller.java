package com.phoneserver.app;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;

import com.phoneserver.app.core.MpayCore;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * v6.5.4 MPay listener assistant direct download + install.
 *
 * One tap downloads the pinned 1.0.1 APK in-app over the
 * built-in routes (MpayCore.listenerDownloadUrls) — no file
 * picker. The download must match the pinned package, signing
 * certificate, size and SHA-256 before the verified copy is
 * kept in private storage and handed to the system installer.
 * Every later install re-verifies first. The supplied package
 * carries no redistribution licence; hosting the unmodified
 * APK as a release asset is at the user's explicit request
 * and must stop if the MPay author objects.
 */
public final class ListenerInstaller {

    private ListenerInstaller() { }

    public static File listenerDir(Context ctx) {
        File dir = new File(ctx.getFilesDir(), "mpay-listener");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    /** Verified local copy, or null when never imported. */
    public static File localApk(Context ctx) {
        File[] files = listenerDir(ctx).listFiles(
                (d, name) -> name.toLowerCase(java.util.Locale.ROOT)
                        .endsWith(".apk"));
        if (files == null || files.length == 0) return null;
        File best = null;
        for (File f : files) {
            if (f.isFile() && (best == null
                    || f.lastModified() > best.lastModified())) {
                best = f;
            }
        }
        return best;
    }

    /**
     * v6.6.5 audit fix #11: real state of the kept local copy.
     * Existence alone used to be shown as "已校验存好" without
     * any check, and a corrupt copy trapped the one-tap entry
     * on a local install that always failed verification with
     * no re-download path. Now the copy is re-verified here;
     * a corrupt one is deleted and reported as CORRUPT so the
     * UI offers one-tap download again.
     */
    public static int localState(Context ctx) {
        File apk = localApk(ctx);
        if (apk == null) return MpayCore.LISTENER_LOCAL_NONE;
        if (verifyFile(ctx, apk).isEmpty()) {
            return MpayCore.LISTENER_LOCAL_READY;
        }
        boolean deleted = apk.delete();
        if (deleted && localApk(ctx) != null) {
            // An older copy remains; judge it on its own.
            return localState(ctx);
        }
        return MpayCore.LISTENER_LOCAL_CORRUPT;
    }

    /** Installed versionCode, or -1 when not installed. */
    public static long installedVersionCode(Context ctx) {
        PackageInfo info = installedInfo(ctx);
        return info == null ? -1 : versionCodeOf(info);
    }

    public static String installedVersionName(Context ctx) {
        PackageInfo info = installedInfo(ctx);
        return info == null || info.versionName == null
                ? "" : info.versionName;
    }

    private static PackageInfo installedInfo(Context ctx) {
        try {
            return ctx.getPackageManager().getPackageInfo(
                    MpayCore.LISTENER_PACKAGE, 0);
        } catch (Exception e) {
            return null;
        }
    }

    private static long versionCodeOf(PackageInfo info) {
        if (Build.VERSION.SDK_INT >= 28) {
            return info.getLongVersionCode();
        }
        return info.versionCode;
    }

    public static final class ImportResult {
        public boolean ok;
        public String message = "";
        public File apk;
    }

    /**
     * Import the user's listener zip/APK, verify it, and keep
     * the verified copy. Blocking; call off the UI thread.
     * A zip may contain the APK plus notes/checksums; only the
     * APK entry is extracted, with size and path guards.
     */
    public static ImportResult importPackage(Context ctx, Uri uri) {
        ImportResult result = new ImportResult();
        File tmp = new File(listenerDir(ctx), "import.tmp");
        File extracted = new File(listenerDir(ctx), "extract.tmp");
        try {
            long total = copyCapped(ctx, uri, tmp);
            if (total <= 0) {
                result.message = "读不到这个文件，换个位置再选一次。";
                return result;
            }
            File apkFile = tmp;
            // An APK is itself a zip; only a wrapper zip (no
            // AndroidManifest.xml at its root) needs extraction.
            if (isZip(tmp) && !looksLikeApk(tmp)) {
                if (!extractApkEntry(tmp, extracted)) {
                    result.message = "这个压缩包里没找到监听助手 "
                            + "APK。请选择 MPAY 监听助手 zip，"
                            + "或直接选里面的 APK。";
                    return result;
                }
                apkFile = extracted;
            }
            String error = verifyFile(ctx, apkFile);
            if (!error.isEmpty()) {
                result.message = error;
                return result;
            }
            PackageInfo info = archiveInfo(ctx, apkFile);
            long code = info == null ? MpayCore.LISTENER_VERSION_CODE
                    : versionCodeOf(info);
            File kept = new File(listenerDir(ctx),
                    "mpay-listener-" + code + ".apk");
            // Replace any older kept copy only after verification.
            File[] old = listenerDir(ctx).listFiles(
                    (d, name) -> name.endsWith(".apk"));
            if (old != null) {
                for (File f : old) {
                    if (!f.equals(kept)) f.delete();
                }
            }
            if (!apkFile.renameTo(kept)) {
                copyFile(apkFile, kept);
                apkFile.delete();
            }
            result.ok = true;
            result.apk = kept;
            result.message = "监听助手校验通过（官方签名"
                    + (code == MpayCore.LISTENER_VERSION_CODE
                            ? "、文件指纹对上" : "")
                    + "），已存到手机里。";
            return result;
        } catch (Exception e) {
            result.message = "导入没成功（已拦下，不影响商城和 "
                    + "MPay）。确认选的是 MPAY 监听助手 zip/APK "
                    + "再试一次。";
            return result;
        } finally {
            tmp.delete();
            extracted.delete();
        }
    }

    /**
     * Download the pinned listener APK directly in-app, verify
     * it, keep it, then open the system installer. Blocking;
     * call off the UI thread. Tries each built-in route in
     * turn; a route that answers with wrong bytes is refused
     * by the pinned SHA-256/signer check, never installed.
     */
    public static String downloadAndInstall(Context ctx) {
        File tmp = new File(listenerDir(ctx), "download.tmp");
        String lastError = "";
        for (String url : MpayCore.listenerDownloadUrls()) {
            try {
                long total = downloadCapped(url, tmp);
                if (total != MpayCore.LISTENER_APK_SIZE) {
                    lastError = "下载不完整（" + total + " 字节）";
                    continue;
                }
                String error = verifyFile(ctx, tmp);
                if (!error.isEmpty()) {
                    lastError = error;
                    continue;
                }
                File kept = new File(listenerDir(ctx),
                        "mpay-listener-"
                                + MpayCore.LISTENER_VERSION_CODE
                                + ".apk");
                File[] old = listenerDir(ctx).listFiles(
                        (d, name) -> name.endsWith(".apk"));
                if (old != null) {
                    for (File f : old) {
                        if (!f.equals(kept)) f.delete();
                    }
                }
                if (!tmp.renameTo(kept)) {
                    copyFile(tmp, kept);
                    tmp.delete();
                }
                return "监听助手已下载并校验通过（官方签名、"
                        + "文件指纹对上）。\n" + installLocal(ctx);
            } catch (Exception e) {
                lastError = String.valueOf(e.getMessage());
            } finally {
                tmp.delete();
            }
        }
        return "监听助手下载没成功，几条线路都没拿到完整"
                + "文件。检查网络（关 VPN 或换 Wi-Fi）再点"
                + "一次一键下载安装。"
                + (lastError.isEmpty() ? ""
                        : "（" + lastError + "）");
    }

    private static long downloadCapped(String url, File dst)
            throws Exception {
        String current = url;
        for (int hop = 0; hop < 6; hop++) {
            HttpURLConnection conn = (HttpURLConnection)
                    new URL(current).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(30000);
            conn.setRequestProperty("User-Agent", "VEYR-Server");
            int code = conn.getResponseCode();
            if (code >= 300 && code < 400) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null || !loc.startsWith("https://")) {
                    throw new IllegalStateException("跳转地址不对");
                }
                current = loc;
                continue;
            }
            if (code != 200) {
                conn.disconnect();
                throw new IllegalStateException("HTTP " + code);
            }
            long total = 0;
            try (InputStream in = conn.getInputStream();
                 OutputStream out = new FileOutputStream(dst)) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > MpayCore.LISTENER_MAX_BYTES) {
                        throw new IllegalStateException("文件太大");
                    }
                    out.write(buf, 0, n);
                }
            } finally {
                conn.disconnect();
            }
            return total;
        }
        throw new IllegalStateException("跳转太多");
    }

    /** Re-verify the kept copy, then open the system installer. */
    public static String installLocal(Context ctx) {
        File apk = localApk(ctx);
        if (apk == null) {
            return "还没下载监听助手。点一键下载安装，"
                    + "APP 内直接下载，不用选文件。";
        }
        String error = verifyFile(ctx, apk);
        if (!error.isEmpty()) {
            // v6.6.5: never trap the user on a corrupt local
            // copy -- clear it so the entry becomes download.
            apk.delete();
            return error + "损坏的本地包已清除，"
                    + "点「一键下载安装监听助手」重新下载。";
        }
        if (!UpdateManager.canInstall(ctx)) {
            try {
                ctx.startActivity(
                        UpdateManager.installPermissionIntent(ctx));
            } catch (Exception ignored) { }
            return "先在刚打开的系统页面允许 VEYR 安装应用，"
                    + "回来再点一次一键安装。";
        }
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(UpdateFileProvider.uriFor(apk),
                            "application/vnd.android"
                                    + ".package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                            | Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(intent);
            return "已打开系统安装页面，点「安装」装好监听助手。"
                    + "已有旧版会覆盖升级，通道和密钥保留，"
                    + "不要先卸载。";
        } catch (Exception e) {
            return "打不开系统安装页面。重启手机后再点一次，"
                    + "或在文件管理里打开你拿到的监听助手 APK 安装。";
        }
    }

    /** Open the installed assistant; false when not installed. */
    public static boolean openListener(Context ctx) {
        try {
            Intent intent = ctx.getPackageManager()
                    .getLaunchIntentForPackage(
                            MpayCore.LISTENER_PACKAGE);
            if (intent == null) return false;
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(intent);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    // ---- verification ------------------------------------------------

    private static String verifyFile(Context ctx, File apk) {
        try {
            if (apk == null || !apk.isFile() || apk.length() <= 0
                    || apk.length() > MpayCore.LISTENER_MAX_BYTES) {
                return "监听助手文件大小不对，没有安装。"
                        + "点一键下载安装重新下载。";
            }
            PackageInfo info = archiveInfo(ctx, apk);
            if (info == null) {
                return "这不是能安装的 APK 文件，没有安装。"
                        + "点一键下载安装重新下载。";
            }
            return MpayCore.verifyListener(info.packageName,
                    versionCodeOf(info), sha256Hex(apk),
                    certSha256(info));
        } catch (Exception e) {
            return "监听助手校验没通过，没有安装。"
                    + "点一键下载安装重新下载。";
        }
    }

    private static PackageInfo archiveInfo(Context ctx, File apk) {
        int flags = Build.VERSION.SDK_INT >= 28
                ? PackageManager.GET_SIGNING_CERTIFICATES
                : PackageManager.GET_SIGNATURES;
        return ctx.getPackageManager().getPackageArchiveInfo(
                apk.getAbsolutePath(), flags);
    }

    private static String certSha256(PackageInfo info)
            throws Exception {
        Signature[] sigs = null;
        if (Build.VERSION.SDK_INT >= 28
                && info.signingInfo != null) {
            sigs = info.signingInfo.getApkContentsSigners();
        }
        if ((sigs == null || sigs.length == 0)
                && info.signatures != null) {
            sigs = info.signatures;
        }
        if (sigs == null || sigs.length == 0) return "";
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        java.util.List<String> parts = new java.util.ArrayList<>();
        for (Signature s : sigs) {
            parts.add(toHex(md.digest(s.toByteArray())));
            md.reset();
        }
        java.util.Collections.sort(parts);
        return String.join(",", parts);
    }

    private static String sha256Hex(File file) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new FileInputStream(file)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        }
        return toHex(md.digest());
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    // ---- file handling -------------------------------------------------

    private static long copyCapped(Context ctx, Uri uri, File dst)
            throws Exception {
        long total = 0;
        try (InputStream in = ctx.getContentResolver()
                        .openInputStream(uri);
             OutputStream out = new FileOutputStream(dst)) {
            if (in == null) return 0;
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > MpayCore.LISTENER_MAX_BYTES) {
                    throw new IllegalStateException("too large");
                }
                out.write(buf, 0, n);
            }
        }
        return total;
    }

    private static boolean isZip(File f) {
        try (InputStream in = new FileInputStream(f)) {
            return in.read() == 'P' && in.read() == 'K';
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean looksLikeApk(File f) {
        try (ZipInputStream zin = new ZipInputStream(
                new FileInputStream(f))) {
            ZipEntry entry;
            while ((entry = zin.getNextEntry()) != null) {
                if ("AndroidManifest.xml".equals(entry.getName())) {
                    return true;
                }
            }
        } catch (Exception ignored) { }
        return false;
    }

    private static boolean extractApkEntry(File zip, File dst)
            throws Exception {
        try (ZipInputStream zin = new ZipInputStream(
                new FileInputStream(zip))) {
            ZipEntry entry;
            while ((entry = zin.getNextEntry()) != null) {
                if (!MpayCore.isListenerApkEntry(entry.getName())) {
                    continue;
                }
                long total = 0;
                try (OutputStream out = new FileOutputStream(dst)) {
                    byte[] buf = new byte[64 * 1024];
                    int n;
                    while ((n = zin.read(buf)) > 0) {
                        total += n;
                        if (total > MpayCore.LISTENER_MAX_BYTES) {
                            throw new IllegalStateException(
                                    "too large");
                        }
                        out.write(buf, 0, n);
                    }
                }
                return total > 0;
            }
        }
        return false;
    }

    private static void copyFile(File src, File dst)
            throws Exception {
        try (InputStream in = new FileInputStream(src);
             OutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }
}
