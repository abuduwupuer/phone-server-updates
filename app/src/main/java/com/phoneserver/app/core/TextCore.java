package com.phoneserver.app.core;

/** Pure-Java label cleanup (desktop-testable).
 *
 * v1.3 bug: clean() stripped every leading code point > 0x2500, which
 * includes ALL Chinese characters. On real phones every button, card
 * title and bottom-nav label rendered empty (white blank boxes), and
 * hint text lost its Chinese opening ("不用同一个 Wi-Fi…" -> "Wi-Fi…").
 * Only emoji / pictograph / dingbat ranges may be stripped now; CJK,
 * kana, hangul and full-width text are always preserved. */
public final class TextCore {

    private TextCore() { }

    private static boolean isDecorative(int cp) {
        return cp >= 0x1F000                       // emoji & pictographs
                || (cp >= 0x2600 && cp <= 0x27BF)  // misc symbols + dingbats
                || (cp >= 0x2B00 && cp <= 0x2BFF)  // arrows/stars (⬆ ⭐)
                || (cp >= 0x25A0 && cp <= 0x25FF)  // geometric shapes (▶ ⏹)
                || (cp >= 0x2300 && cp <= 0x23FF)  // misc technical (⏰)
                || (cp >= 0x2190 && cp <= 0x21FF)  // arrows
                || cp == 0xFE0F                    // variation selector
                || cp == 0x200D                    // ZWJ (emoji sequences)
                || cp == 0x2022;                   // bullet •
    }

    /** Strip leading emoji/symbols from legacy labels, keep real text. */
    public static String cleanLabel(String text) {
        if (text == null) return "";
        String t = text.trim();
        while (!t.isEmpty()) {
            int cp = t.codePointAt(0);
            if (isDecorative(cp)) {
                t = t.substring(Character.charCount(cp)).trim();
            } else break;
        }
        return t;
    }
}
