package com.phoneserver.app.core;

import java.util.Locale;

/** Generic image-format sniffing shared by site icons (v6.0.0:
    extracted from the removed payment module; no payment logic). */
public final class ImageCore {
    public static final long MAX_IMAGE_BYTES = 200L * 1024 * 1024;
    public static final String[] ALLOWED_EXTS = {"png", "jpg", "webp", "gif"};
    private ImageCore() { }
    public static String normalizeExt(String ext) {
        if (ext == null) return "";
        String e = ext.trim().toLowerCase(Locale.ROOT);
        if (e.startsWith(".")) e = e.substring(1);
        if (e.equals("jpeg")) e = "jpg";
        for (String ok : ALLOWED_EXTS) {
            if (ok.equals(e)) return e;
        }
        return "";
    }

    public static String sniffExt(byte[] head) {
        if (head == null) return "";
        if (head.length >= 8
                && (head[0] & 0xFF) == 0x89 && head[1] == 'P'
                && head[2] == 'N' && head[3] == 'G'
                && head[4] == 0x0D && head[5] == 0x0A
                && head[6] == 0x1A && head[7] == 0x0A) {
            return "png";
        }
        if (head.length >= 3
                && (head[0] & 0xFF) == 0xFF && (head[1] & 0xFF) == 0xD8
                && (head[2] & 0xFF) == 0xFF) {
            return "jpg";
        }
        if (head.length >= 6
                && head[0] == 'G' && head[1] == 'I' && head[2] == 'F'
                && head[3] == '8' && (head[4] == '7' || head[4] == '9')
                && head[5] == 'a') {
            return "gif";
        }
        if (head.length >= 12
                && head[0] == 'R' && head[1] == 'I' && head[2] == 'F'
                && head[3] == 'F' && head[8] == 'W' && head[9] == 'E'
                && head[10] == 'B' && head[11] == 'P') {
            return "webp";
        }
        return "";
    }

    public static boolean acceptOriginalBytes(String sniffedExt) {
        return !normalizeExt(sniffedExt).isEmpty();
    }

    public static String sniffBrand(byte[] head) {
        String ext = sniffExt(head);
        if (!ext.isEmpty()) return ext.toUpperCase(Locale.ROOT);
        if (head == null) return "";
        if (head.length >= 12 && head[4] == 'f' && head[5] == 't'
                && head[6] == 'y' && head[7] == 'p') {
            String brand = new String(head, 8, 4,
                    java.nio.charset.StandardCharsets.US_ASCII)
                    .trim().toLowerCase(Locale.ROOT);
            if (brand.startsWith("hei") || brand.startsWith("hev")
                    || brand.equals("mif1") || brand.equals("msf1")) {
                return "HEIC/HEIF";
            }
            if (brand.startsWith("avif") || brand.startsWith("avis")) {
                return "AVIF";
            }
            return "MP4类容器(" + brand + ")";
        }
        if (head.length >= 2 && head[0] == 'B' && head[1] == 'M') {
            return "BMP";
        }
        if (head.length >= 4
                && ((head[0] == 'I' && head[1] == 'I'
                        && head[2] == 42 && head[3] == 0)
                    || (head[0] == 'M' && head[1] == 'M'
                        && head[2] == 0 && head[3] == 42))) {
            return "TIFF";
        }
        if (head.length >= 4 && head[0] == 'P' && head[1] == 'K') {
            return "ZIP压缩包";
        }
        if (head.length >= 4 && head[0] == '%' && head[1] == 'P'
                && head[2] == 'D' && head[3] == 'F') {
            return "PDF";
        }
        return "";
    }
}
