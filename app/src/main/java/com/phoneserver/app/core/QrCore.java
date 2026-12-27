package com.phoneserver.app.core;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;

import java.util.EnumMap;
import java.util.Map;

/**
 * QR code generation via ZXing core 3.5.3 (Apache License 2.0, license
 * bundled in assets/licenses/zxing-LICENSE.txt). Returns a boolean matrix
 * so both Android UI and desktop tests can use it.
 */
public final class QrCore {

    private QrCore() { }

    /** Encode text as a QR module matrix (true = black). Size = modules. */
    public static boolean[][] encode(String text, int size) throws WriterException {
        if (text == null || text.isEmpty()) {
            throw new IllegalArgumentException("二维码内容不能为空");
        }
        Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
        hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M);
        hints.put(EncodeHintType.CHARACTER_SET, "UTF-8");
        hints.put(EncodeHintType.MARGIN, 1);
        BitMatrix matrix = new QRCodeWriter().encode(
                text, BarcodeFormat.QR_CODE, size, size, hints);
        boolean[][] out = new boolean[matrix.getHeight()][matrix.getWidth()];
        for (int y = 0; y < matrix.getHeight(); y++) {
            for (int x = 0; x < matrix.getWidth(); x++) {
                out[y][x] = matrix.get(x, y);
            }
        }
        return out;
    }
}
