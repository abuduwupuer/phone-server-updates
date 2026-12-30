package com.phoneserver.app;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.ImageFormat;
import android.hardware.Camera;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.common.HybridBinarizer;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * v4.2.5 扫码搬家: camera QR scanner (ZXing decode). Returns the
 * scanned text in the "payload" extra. Camera permission is
 * asked here; denial shows plain guidance with a settings jump,
 * never a dead end. Uses the legacy Camera API for the widest
 * vivo/OEM compatibility at minSdk 26.
 */
public class QrScanActivity extends Activity
        implements SurfaceHolder.Callback, Camera.PreviewCallback {

    private static final int REQ_CAMERA = 1;

    private SurfaceView preview;
    private TextView status;
    private Camera camera;
    private boolean decoding;
    private boolean finished;
    private long lastDecodeMs;
    private final MultiFormatReader reader = new MultiFormatReader();

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        Map<DecodeHintType, Object> hints =
                new EnumMap<>(DecodeHintType.class);
        hints.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);
        hints.put(DecodeHintType.POSSIBLE_FORMATS,
                java.util.Collections.singletonList(
                        com.google.zxing.BarcodeFormat.QR_CODE));
        reader.setHints(hints);

        FrameLayout root = new FrameLayout(this);
        preview = new SurfaceView(this);
        preview.getHolder().addCallback(this);
        root.addView(preview, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));

        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.VERTICAL);
        bottom.setPadding(dp(24), dp(16), dp(24), dp(24));
        bottom.setBackgroundColor(0xCC101418);
        status = new TextView(this);
        status.setText("把旧手机上的搬家二维码对准画面，"
                + "两台手机要连同一个 Wi-Fi。");
        status.setTextColor(0xFFFFFFFF);
        status.setTextSize(15);
        bottom.addView(status);
        Button cancel = new Button(this);
        cancel.setText("取消");
        cancel.setOnClickListener(v -> finish());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        bottom.addView(cancel, lp);
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT);
        blp.gravity = Gravity.BOTTOM;
        root.addView(bottom, blp);
        setContentView(root);

        if (checkSelfPermission(Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(
                    new String[]{Manifest.permission.CAMERA},
                    REQ_CAMERA);
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources()
                .getDisplayMetrics().density);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode,
                                           String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions,
                grantResults);
        if (requestCode != REQ_CAMERA) return;
        if (grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            startCamera();
        } else {
            status.setText("没给相机权限就扫不了码。点下面按钮去"
                    + "设置里允许「相机」，回来就能扫；"
                    + "或者用「从旧手机导入」选搬家包文件。");
            Button open = new Button(this);
            open.setText("去设置允许相机");
            open.setOnClickListener(v -> {
                try {
                    Intent i = new Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:" + getPackageName()));
                    startActivity(i);
                } catch (Exception ignored) { }
            });
            LinearLayout parent = (LinearLayout) status.getParent();
            parent.addView(open, 1);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (checkSelfPermission(Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED) {
            startCamera();
        }
    }

    @Override
    protected void onPause() {
        stopCamera();
        super.onPause();
    }

    private synchronized void startCamera() {
        if (camera != null || finished) return;
        if (preview.getHolder().getSurface() == null
                || !preview.getHolder().getSurface().isValid()) {
            return; // surfaceCreated will retry
        }
        try {
            camera = Camera.open();
            Camera.Parameters params = camera.getParameters();
            Camera.Size best = null;
            for (Camera.Size s : params.getSupportedPreviewSizes()) {
                if (s.width >= 640 && s.width <= 1920
                        && (best == null
                                || s.width > best.width)) {
                    best = s;
                }
            }
            if (best != null) {
                params.setPreviewSize(best.width, best.height);
            }
            params.setPreviewFormat(ImageFormat.NV21);
            List<String> focus = params.getSupportedFocusModes();
            if (focus != null && focus.contains(
                    Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE)) {
                params.setFocusMode(
                        Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
            }
            camera.setParameters(params);
            camera.setDisplayOrientation(displayOrientation());
            camera.setPreviewDisplay(preview.getHolder());
            camera.setPreviewCallback(this);
            camera.startPreview();
        } catch (Exception e) {
            stopCamera();
            status.setText("相机打不开，可能被别的软件占用了。"
                    + "关掉相机类软件再回来扫，或者用"
                    + "「从旧手机导入」选搬家包文件。");
        }
    }

    private synchronized void stopCamera() {
        if (camera == null) return;
        try { camera.setPreviewCallback(null); }
        catch (Exception ignored) { }
        try { camera.stopPreview(); } catch (Exception ignored) { }
        try { camera.release(); } catch (Exception ignored) { }
        camera = null;
    }

    private int displayOrientation() {
        int rotation = getWindowManager().getDefaultDisplay()
                .getRotation();
        int degrees = 0;
        switch (rotation) {
            case Surface.ROTATION_90: degrees = 90; break;
            case Surface.ROTATION_180: degrees = 180; break;
            case Surface.ROTATION_270: degrees = 270; break;
            default: break;
        }
        Camera.CameraInfo info = new Camera.CameraInfo();
        Camera.getCameraInfo(0, info);
        return (info.orientation - degrees + 360) % 360;
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        if (checkSelfPermission(Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED) {
            startCamera();
        }
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format,
                               int width, int height) { }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        stopCamera();
    }

    @Override
    public void onPreviewFrame(byte[] data, Camera cam) {
        if (finished || decoding || data == null) return;
        long now = System.currentTimeMillis();
        if (now - lastDecodeMs < 120) return;
        lastDecodeMs = now;
        decoding = true;
        final Camera.Size size;
        try {
            size = cam.getParameters().getPreviewSize();
        } catch (Exception e) {
            decoding = false;
            return;
        }
        final byte[] frame = data;
        new Thread(() -> {
            String text = null;
            try {
                text = decode(frame, size.width, size.height);
            } catch (Throwable ignored) { }
            decoding = false;
            if (text != null && !finished) {
                finished = true;
                final String payload = text;
                runOnUiThread(() -> {
                    Intent result = new Intent();
                    result.putExtra("payload", payload);
                    setResult(RESULT_OK, result);
                    finish();
                });
            }
        }, "qr-decode").start();
    }

    /** Decode NV21 frame; tries as-is and rotated 90 degrees. */
    private String decode(byte[] data, int width, int height) {
        String text = tryDecode(data, width, height);
        if (text != null) return text;
        // Portrait phones deliver landscape frames: rotate the
        // Y plane so the QR is upright for ZXing.
        byte[] rotated = new byte[width * height];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                rotated[x * height + (height - 1 - y)] =
                        data[y * width + x];
            }
        }
        return tryDecode(rotated, height, width);
    }

    private String tryDecode(byte[] yuv, int width, int height) {
        try {
            PlanarYUVLuminanceSource source =
                    new PlanarYUVLuminanceSource(
                            yuv, width, height, 0, 0,
                            width, height, false);
            BinaryBitmap bitmap = new BinaryBitmap(
                    new HybridBinarizer(source));
            Result result = reader.decodeWithState(bitmap);
            return result == null ? null : result.getText();
        } catch (Throwable e) {
            return null;
        } finally {
            reader.reset();
        }
    }
}
