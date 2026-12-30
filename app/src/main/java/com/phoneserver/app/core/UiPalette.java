package com.phoneserver.app.core;

/** Single source of truth for UI colors (pure Java, desktop-testable).
 *
 * v4.1 design system — premium glassmorphism, low cost: translucent
 * gradient cards with a highlight stroke and soft shadow over a
 * tinted gradient canvas (plain Drawables, no real-time full-screen
 * blur). Deep / light / follow-system themes plus a small set of
 * accent choices; every accent reaches WCAG AA (>= 4.5:1) as text
 * on its card and with white text on its fill, in BOTH modes.
 * Semantic colors stay small (status dots/badges); display text is
 * neutral. Tests in TestMain verify every pair, including the
 * effective color of translucent glass over the canvas. */
public final class UiPalette {

    private UiPalette() { }

    // Canvas: soft vertical gradient (aurora-tinted, still quiet).
    public static final int LIGHT_BG_TOP = 0xFFEEF3F8;
    public static final int LIGHT_BG_BOTTOM = 0xFFE1EAF3;
    public static final int LIGHT_CARD = 0xFFFFFFFF;
    public static final int LIGHT_INPUT_BG = 0xFFEDF1F6;
    public static final int DARK_BG_TOP = 0xFF0B1220;
    public static final int DARK_BG_BOTTOM = 0xFF060A12;
    public static final int DARK_CARD = 0xFF141D2C;
    public static final int DARK_INPUT_BG = 0xFF1B2638;

    // Glass card fills: translucent gradient, highlight stroke.
    // Effective color over the canvas is contrast-tested.
    public static final int LIGHT_GLASS_TOP = 0xD9FFFFFF;
    public static final int LIGHT_GLASS_BOTTOM = 0xBFF2F6FB;
    public static final int LIGHT_GLASS_STROKE = 0xB3FFFFFF;
    public static final int DARK_GLASS_TOP = 0xB31E2A3D;
    public static final int DARK_GLASS_BOTTOM = 0x99111827;
    public static final int DARK_GLASS_STROKE = 0x59FFFFFF;

    // Text: neutral in both modes, never tinted.
    public static final int LIGHT_TEXT = 0xFF1A1A1A;
    public static final int LIGHT_MUTED = 0xFF5F6368;
    public static final int DARK_TEXT = 0xFFEEF1F2;
    public static final int DARK_MUTED = 0xFF9DA3A6;

    // The single primary. LIGHT_* is used as text/fill on light;
    // DARK_ACCENT is the lighter tint for text/icons on dark, while
    // filled buttons always use PRIMARY_FILL (white text >= 4.5:1).
    public static final int PRIMARY_FILL = 0xFF0E7490;
    public static final int LIGHT_ACCENT = 0xFF0E7490;
    public static final int DARK_ACCENT = 0xFF22D3EE;
    // Legacy names collapse onto the one primary: no second hue.
    public static final int LIGHT_ACCENT_BLUE = LIGHT_ACCENT;
    public static final int LIGHT_ACCENT_VIOLET = LIGHT_ACCENT;
    public static final int DARK_ACCENT_BLUE = DARK_ACCENT;
    public static final int DARK_ACCENT_VIOLET = DARK_ACCENT;

    // Semantic status colors: small dots/badges only, never big text.
    public static final int LIGHT_SUCCESS = 0xFF2E7D4F;
    public static final int LIGHT_WARNING = 0xFF9A6B1A;
    public static final int LIGHT_DANGER = 0xFFB03A3A;
    public static final int DARK_SUCCESS = 0xFF34D399;
    public static final int DARK_WARNING = 0xFFFBBF24;
    public static final int DARK_DANGER = 0xFFF87171;

    // Signature gradient (default accent): white text on every
    // stop reaches AA; tests verify. Accent choices below carry
    // their own gradient end.
    public static final int[] GRADIENT_SIGNATURE =
            {PRIMARY_FILL, 0xFF155E9C};
    public static final int[] GRADIENT_ORANGE = GRADIENT_SIGNATURE;
    public static final int[] GRADIENT_PURPLE = GRADIENT_SIGNATURE;
    public static final int[] GRADIENT_RED = GRADIENT_SIGNATURE;
    public static final int[] GRADIENT_BLUE = GRADIENT_SIGNATURE;

    // Hero/status card: glass gradient stops (neutral text on top).
    public static final int[] HERO_LIGHT =
            {LIGHT_GLASS_TOP, LIGHT_GLASS_BOTTOM};
    public static final int[] HERO_DARK =
            {DARK_GLASS_TOP, DARK_GLASS_BOTTOM};

    // ---- themes + accents (v4.1) -------------------------------------
    // Persisted by UiKit in prefs; pure logic here so tests cover it.
    public static final int THEME_SYSTEM = 0;
    public static final int THEME_LIGHT = 1;
    public static final int THEME_DARK = 2;
    /** Upgrade default keeps the established dark look until the
        user picks otherwise in 我的 → 外观. */
    public static final int THEME_DEFAULT = THEME_DARK;
    public static final String[] THEME_LABELS =
            {"跟随系统", "浅色", "深色"};

    public static int clampThemeMode(int mode) {
        return mode == THEME_LIGHT || mode == THEME_DARK
                ? mode : THEME_SYSTEM;
    }

    /** Resolve a stored mode against the system night flag. */
    public static boolean resolveDark(int mode, boolean systemNight) {
        if (mode == THEME_DARK) return true;
        if (mode == THEME_LIGHT) return false;
        return systemNight;
    }

    // Limited accent set: each row is {fill, lightText, darkText,
    // gradientEnd}. Fill carries white text; lightText sits on the
    // light card; darkText on the dark card — all >= 4.5:1.
    public static final String[] ACCENT_LABELS =
            {"青蓝", "靛蓝", "翡翠", "琥珀", "玫红", "紫罗兰"};
    public static final int[][] ACCENTS = {
            {PRIMARY_FILL, LIGHT_ACCENT, DARK_ACCENT, 0xFF155E9C},
            {0xFF4338CA, 0xFF4338CA, 0xFFA5B4FC, 0xFF3730A3},
            {0xFF047857, 0xFF047857, 0xFF34D399, 0xFF065F46},
            {0xFFB45309, 0xFFB45309, 0xFFFBBF24, 0xFF92400E},
            {0xFFBE123C, 0xFFBE123C, 0xFFFDA4AF, 0xFF9F1239},
            {0xFF6D28D9, 0xFF6D28D9, 0xFFC4B5FD, 0xFF5B21B6},
    };

    public static int clampAccent(int index) {
        return index < 0 || index >= ACCENTS.length ? 0 : index;
    }

    public static int accentFill(int index) {
        return ACCENTS[clampAccent(index)][0];
    }

    public static int accentText(int index, boolean dark) {
        return ACCENTS[clampAccent(index)][dark ? 2 : 1];
    }

    public static int[] accentGradient(int index) {
        int[] a = ACCENTS[clampAccent(index)];
        return new int[]{a[0], a[3]};
    }

    /** Effective opaque color of a translucent fg over opaque bg. */
    public static int blendOver(int fg, int bg) {
        int alpha = (fg >>> 24) & 0xFF;
        int r = (((fg >> 16) & 0xFF) * alpha
                + ((bg >> 16) & 0xFF) * (255 - alpha)) / 255;
        int g = (((fg >> 8) & 0xFF) * alpha
                + ((bg >> 8) & 0xFF) * (255 - alpha)) / 255;
        int b = ((fg & 0xFF) * alpha
                + (bg & 0xFF) * (255 - alpha)) / 255;
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    // Log code card: neutral dark, neutral text.
    public static final int LOG_BG = 0xFF070A0E;
    public static final int LOG_TEXT = 0xFFC7F9E5;

    public static final int WHITE = 0xFFFFFFFF;

    // ---- v6.1 design tokens: one spacing / radius / type system ----
    public static final int PAGE_PADDING_DP = 16;
    public static final int CARD_PADDING_DP = 16;
    public static final int CARD_RADIUS_DP = 20;
    public static final int CARD_SPACING_DP = 12;
    public static final int BUTTON_HEIGHT_DP = 48;
    public static final int BUTTON_SMALL_HEIGHT_DP = 44;
    public static final int BUTTON_RADIUS_DP = 16;
    public static final int ICON_SIZE_DP = 24;
    public static final float TEXT_PAGE_TITLE = 22f;
    public static final float TEXT_CARD_TITLE = 16f;
    public static final float TEXT_BODY = 14f;
    public static final float TEXT_AUX = 12f;
    public static final float TEXT_MAX = 22f;
    public static final float TEXT_METRIC = 28f;
    public static final float TEXT_CAPTION = 12f;

    /** Normalize any legacy requested size onto the v2.5 scale so no
        call site can render poster-sized letters again. */
    public static float normalizeTextSize(float requested) {
        if (requested >= 24f) return TEXT_METRIC;
        if (requested >= 20f) return TEXT_PAGE_TITLE;
        if (requested >= 18.5f) return 17f;
        if (requested >= 17f) return 16f;
        if (requested >= 16f) return TEXT_CARD_TITLE;
        if (requested >= 15f) return 14.5f;
        if (requested >= 14.25f) return TEXT_BODY;
        return requested;
    }

    /** WCAG contrast ratio between two ARGB colors (alpha ignored;
        callers pass the effective opaque colors). */
    public static double contrastRatio(int fg, int bg) {
        double l1 = luminance(fg);
        double l2 = luminance(bg);
        double hi = Math.max(l1, l2);
        double lo = Math.min(l1, l2);
        return (hi + 0.05) / (lo + 0.05);
    }

    private static double luminance(int argb) {
        double r = channel((argb >> 16) & 0xFF);
        double g = channel((argb >> 8) & 0xFF);
        double b = channel(argb & 0xFF);
        return 0.2126 * r + 0.7152 * g + 0.0722 * b;
    }

    private static double channel(int v) {
        double s = v / 255.0;
        return s <= 0.03928 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4);
    }
}
