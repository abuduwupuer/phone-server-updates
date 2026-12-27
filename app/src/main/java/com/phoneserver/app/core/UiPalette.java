package com.phoneserver.app.core;

/** Single source of truth for UI colors (pure Java, desktop-testable).
 *
 * v2.5 design system — restrained, professional tool software:
 * neutral gray scale base, ONE low-saturation primary (slate blue)
 * for primary buttons and selected states, semantic colors only for
 * small status dots/badges. No gradients (legacy gradient arrays are
 * solid primary now), no colored display text, no glow/glass.
 * Every text color reaches WCAG AA (>= 4.5:1) on its background in
 * BOTH light and dark mode; tests in TestMain verify the pairs. */
public final class UiPalette {

    private UiPalette() { }

    // Canvas / cards: flat neutral gray, no gradient stops.
    public static final int LIGHT_BG_TOP = 0xFFF5F5F4;
    public static final int LIGHT_BG_BOTTOM = 0xFFF5F5F4;
    public static final int LIGHT_CARD = 0xFFFFFFFF;
    public static final int LIGHT_INPUT_BG = 0xFFF0F0EF;
    public static final int DARK_BG_TOP = 0xFF0C0D0D;
    public static final int DARK_BG_BOTTOM = 0xFF0C0D0D;
    public static final int DARK_CARD = 0xFF151616;
    public static final int DARK_INPUT_BG = 0xFF1F2021;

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

    // Legacy gradient arrays: solid primary, so any remaining call
    // site renders flat. Tests assert every stop is identical.
    public static final int[] GRADIENT_SIGNATURE =
            {PRIMARY_FILL, PRIMARY_FILL};
    public static final int[] GRADIENT_ORANGE =
            {PRIMARY_FILL, PRIMARY_FILL};
    public static final int[] GRADIENT_PURPLE =
            {PRIMARY_FILL, PRIMARY_FILL};
    public static final int[] GRADIENT_RED =
            {PRIMARY_FILL, PRIMARY_FILL};
    public static final int[] GRADIENT_BLUE =
            {PRIMARY_FILL, PRIMARY_FILL};

    // Hero/status card is a plain card now (neutral text on top).
    public static final int[] HERO_LIGHT =
            {LIGHT_CARD, LIGHT_CARD};
    public static final int[] HERO_DARK =
            {DARK_CARD, DARK_CARD};

    // Log code card: neutral dark, neutral text.
    public static final int LOG_BG = 0xFF070A0E;
    public static final int LOG_TEXT = 0xFFC7F9E5;

    public static final int WHITE = 0xFFFFFFFF;

    // ---- type scale (sp): one step smaller, strict hierarchy ----
    public static final float TEXT_PAGE_TITLE = 20f;
    public static final float TEXT_CARD_TITLE = 15.5f;
    public static final float TEXT_BODY = 14f;
    public static final float TEXT_AUX = 12.5f;
    public static final float TEXT_MAX = 20f;

    /** Normalize any legacy requested size onto the v2.5 scale so no
        call site can render poster-sized letters again. */
    public static float normalizeTextSize(float requested) {
        if (requested >= 21f) return TEXT_PAGE_TITLE;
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
