package com.phoneserver.app.core;

import java.util.Calendar;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;

/**
 * v2.8.0 ad slot: pure-Java logic (no Android, no JSON lib) behind
 * the home-page ad card and the 「广告与收入」 page.
 *
 * The owner can publish a tiny remote ad.json, e.g.
 *   {"enabled":true,"title":"某某小店开业","body":"全场八折，点开看看",
 *    "imageUrl":"https://example.com/ad.png",
 *    "linkUrl":"https://example.com/shop",
 *    "contact":"微信 abc123","updatedAt":"2026-12-25"}
 * The app fetches it when it can and caches the text; this class
 * only turns that text into a safe {@link Ad}. Anything unusable
 * (empty, broken JSON, missing title/body, wrong-typed switch)
 * falls back to our own house ad promoting the built-in 发卡商城
 * template and renting this slot out, so the card is never blank
 * or broken. {@code "enabled":false} is the one deliberate way to
 * hide the card entirely.
 *
 * Safety: linkUrl / imageUrl are kept only when they are plain
 * https addresses — http, javascript:, intent:, file: and friends
 * are dropped (the text ad still shows, it just is not tappable).
 * Every field is length-capped so a hostile or sloppy ad.json
 * cannot blow up the layout.
 *
 * Impression / click counting lives here too: {@link Counts} is
 * serialized to one prefs string, today resets when the date
 * rolls over, lifetime totals are kept.
 *
 * All beginner-facing copy here must stay clear of
 * {@link EasyCore#BANNED_EASY_TERMS}; tests scan {@link #allCopy()}.
 */
public final class AdCore {

    private AdCore() { }

    /** ad.json is tiny; anything bigger is not an ad. */
    public static final int MAX_JSON_CHARS = 64 * 1024;
    public static final int MAX_TITLE_CHARS = 40;
    public static final int MAX_BODY_CHARS = 200;
    public static final int MAX_CONTACT_CHARS = 80;
    public static final int MAX_URL_CHARS = 512;
    public static final int MAX_UPDATED_AT_CHARS = 32;

    // ---- house ad (shown until a remote ad.json says otherwise) ----

    public static final String DEFAULT_TITLE = "开个自己的发卡小店";
    public static final String DEFAULT_BODY =
            "用内置的发卡商城模板，几分钟就能开店卖卡密，客人付款后"
            + "自动发货，钱直接到你自己账上。这个位置也能出租给别人"
            + "打广告，展示和点击都会帮你记着。";
    public static final String DEFAULT_CONTACT =
            "想在这个位置打广告？到「我的」页的「广告与收入」里"
            + "改成你的联系方式，客人就能找到你。";

    /** One ad, ready to render. Strings are never null. */
    public static final class Ad {
        /** False only when the remote switch deliberately turned
         *  the slot off; the house ad is always enabled. */
        public boolean enabled = true;
        public String title = "";
        public String body = "";
        /** https only, "" when absent or dropped as unsafe. */
        public String imageUrl = "";
        /** https only, "" when absent or dropped as unsafe. */
        public String linkUrl = "";
        public String contact = "";
        /** Free-form stamp from ad.json (date text or epoch), may
         *  be "" — display only, never parsed for decisions. */
        public String updatedAt = "";
        /** True when this is the built-in house ad, not remote. */
        public boolean isDefault;

        public boolean hasImage() { return !imageUrl.isEmpty(); }
        public boolean hasLink() { return !linkUrl.isEmpty(); }
        public boolean hasContact() { return !contact.isEmpty(); }
    }

    /** The built-in house ad: 发卡商城 template + slot for rent. */
    public static Ad defaultAd() {
        Ad ad = new Ad();
        ad.enabled = true;
        ad.title = DEFAULT_TITLE;
        ad.body = DEFAULT_BODY;
        ad.contact = DEFAULT_CONTACT;
        ad.isDefault = true;
        return ad;
    }

    /**
     * Parse remote ad.json text. Never returns null and never
     * throws: empty / broken / oversized input, a missing or
     * wrong-typed title or body, or an unrecognizable switch all
     * yield {@link #defaultAd()}. A recognizable
     * {@code "enabled":false} yields a disabled ad (hide the card)
     * even when no other field is present. imageUrl / linkUrl /
     * contact / updatedAt are optional; unsafe URLs are dropped,
     * not fatal. Unknown fields are ignored.
     */
    public static Ad parse(String json) {
        if (json == null || json.length() > MAX_JSON_CHARS) {
            return defaultAd();
        }
        Map<String, String> f = UpdateCore.parseFlatJsonObject(json);
        if (f == null) return defaultAd();

        Boolean enabled = parseEnabled(f.get("enabled"));
        if (f.containsKey("enabled") && enabled == null) {
            // Switch present but unreadable ("off", {}, ...): do
            // not guess whether they wanted the slot on or off.
            return defaultAd();
        }
        if (Boolean.FALSE.equals(enabled)) {
            Ad off = new Ad();
            off.enabled = false;
            off.title = cleanText(f.get("title"), MAX_TITLE_CHARS, false);
            off.body = cleanText(f.get("body"), MAX_BODY_CHARS, true);
            off.contact = cleanText(f.get("contact"),
                    MAX_CONTACT_CHARS, false);
            off.updatedAt = cleanText(f.get("updatedAt"),
                    MAX_UPDATED_AT_CHARS, false);
            return off;
        }

        // Title and body are the ad; without both (or with a
        // nested object/array where text belongs) it is not one.
        if (isWrongType(f.get("title")) || isWrongType(f.get("body"))) {
            return defaultAd();
        }
        String title = cleanText(f.get("title"), MAX_TITLE_CHARS, false);
        String body = cleanText(f.get("body"), MAX_BODY_CHARS, true);
        if (title.isEmpty() || body.isEmpty()) return defaultAd();

        Ad ad = new Ad();
        ad.enabled = true;
        ad.title = title;
        ad.body = body;
        ad.imageUrl = safeHttpsUrl(f.get("imageUrl"));
        ad.linkUrl = safeHttpsUrl(f.get("linkUrl"));
        ad.contact = isWrongType(f.get("contact")) ? ""
                : cleanText(f.get("contact"), MAX_CONTACT_CHARS, false);
        ad.updatedAt = isWrongType(f.get("updatedAt")) ? ""
                : cleanText(f.get("updatedAt"),
                        MAX_UPDATED_AT_CHARS, false);
        ad.isDefault = false;
        return ad;
    }

    /** Show the card at all? Off switch or blank text hides it. */
    public static boolean shouldShow(Ad ad) {
        return ad != null && ad.enabled
                && !ad.title.trim().isEmpty()
                && !ad.body.trim().isEmpty();
    }

    /**
     * Strict https check for ad links/images. Unlike
     * {@link UpdateCore#isHttpsUrl} there is no http loopback
     * exception: an ad must never downgrade to plain http.
     * Returns the trimmed URL, or "" when it must be dropped.
     */
    public static String safeHttpsUrl(String url) {
        if (url == null) return "";
        String u = url.trim();
        if (u.isEmpty() || u.length() > MAX_URL_CHARS) return "";
        if (!u.toLowerCase(java.util.Locale.ROOT)
                .startsWith("https://")) {
            return "";
        }
        return UpdateCore.isHttpsUrl(u) ? u : "";
    }

    /** true/false boolean, "true"/"false" text, or 1/0; else null. */
    private static Boolean parseEnabled(String raw) {
        if (raw == null) return null;
        String v = raw.trim().toLowerCase(java.util.Locale.ROOT);
        if (v.equals("true") || v.equals("1")) return Boolean.TRUE;
        if (v.equals("false") || v.equals("0")) return Boolean.FALSE;
        return null;
    }

    /** Nested object/array where a text field belongs. Plain
     *  numbers/booleans read as their text ("123") and are fine. */
    private static boolean isWrongType(String raw) {
        if (raw == null) return false;
        String v = raw.trim();
        return v.startsWith("{") || v.startsWith("[");
    }

    /**
     * Trim, strip control characters (body keeps line breaks),
     * collapse runs of blanks on one-line fields, and cap the
     * length with an ellipsis so layout stays sane.
     */
    private static String cleanText(String raw, int maxChars,
                                    boolean keepNewlines) {
        if (raw == null) return "";
        StringBuilder sb = new StringBuilder(raw.length());
        boolean lastWasBlank = true; // also trims the head
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\n' && keepNewlines) {
                if (!lastWasBlank) sb.append('\n');
                lastWasBlank = true;
                continue;
            }
            if (c <= ' ' || c == 0x7f) {
                if (!lastWasBlank) sb.append(' ');
                lastWasBlank = true;
                continue;
            }
            sb.append(c);
            lastWasBlank = false;
        }
        String s = sb.toString().trim();
        if (s.length() > maxChars) {
            s = s.substring(0, maxChars).trim() + "…";
        }
        return s;
    }

    // ---- impression / click counting ----

    /**
     * Counts for the 「广告与收入」 page. {@code day} is the local
     * date the today numbers belong to (yyyy-MM-dd); when the
     * date moves on, today resets and the totals carry over.
     */
    public static final class Counts {
        public String day = "";
        public long todayImpressions;
        public long todayClicks;
        public long totalImpressions;
        public long totalClicks;
    }

    /** Local date key "yyyy-MM-dd" for an epoch-ms instant. */
    public static String dateKey(long epochMs, TimeZone tz) {
        Calendar cal = Calendar.getInstance(
                tz == null ? TimeZone.getDefault() : tz);
        cal.setTimeInMillis(epochMs);
        return String.format(java.util.Locale.ROOT, "%04d-%02d-%02d",
                cal.get(Calendar.YEAR),
                cal.get(Calendar.MONTH) + 1,
                cal.get(Calendar.DAY_OF_MONTH));
    }

    /** Today's local date key, for the common call site. */
    public static String todayKey() {
        return dateKey(System.currentTimeMillis(), null);
    }

    /**
     * Read counts back from the prefs string written by
     * {@link #serializeCounts}. Empty / garbled input yields fresh
     * zero counts for {@code today}; a stored day other than
     * {@code today} (yesterday, or a clock that jumped) resets
     * the today numbers and keeps the lifetime totals. Never
     * returns null.
     */
    public static Counts parseCounts(String stored, String today) {
        Counts c = new Counts();
        c.day = isDateKey(today) ? today : todayKey();
        if (stored == null) return c;
        String[] p = stored.trim().split("\\|", -1);
        // v1|yyyy-MM-dd|todayImpressions|todayClicks|totalImp|totalClicks
        if (p.length != 6 || !"v1".equals(p[0]) || !isDateKey(p[1])) {
            return c;
        }
        long ti = parseCount(p[2]);
        long tc = parseCount(p[3]);
        long totI = parseCount(p[4]);
        long totC = parseCount(p[5]);
        if (ti < 0 || tc < 0 || totI < 0 || totC < 0) return c;
        c.totalImpressions = Math.max(totI, ti);
        c.totalClicks = Math.max(totC, tc);
        if (p[1].equals(c.day)) {
            c.todayImpressions = ti;
            c.todayClicks = tc;
        }
        return c;
    }

    /** One prefs string: "v1|2026-12-25|12|3|340|56". */
    public static String serializeCounts(Counts c) {
        if (c == null) c = parseCounts(null, null);
        String day = isDateKey(c.day) ? c.day : todayKey();
        return "v1|" + day
                + "|" + Math.max(0, c.todayImpressions)
                + "|" + Math.max(0, c.todayClicks)
                + "|" + Math.max(0, c.totalImpressions)
                + "|" + Math.max(0, c.totalClicks);
    }

    /** Count one showing. Rolls today over first when the date
     *  changed since the counts were loaded. Mutates and returns
     *  {@code c} (fresh counts when null) so the caller can save
     *  {@link #serializeCounts} right away. */
    public static Counts recordImpression(Counts c, String today) {
        c = rollOver(c, today);
        c.todayImpressions++;
        c.totalImpressions++;
        return c;
    }

    /** Count one tap. Same roll-over contract as impressions. */
    public static Counts recordClick(Counts c, String today) {
        c = rollOver(c, today);
        c.todayClicks++;
        c.totalClicks++;
        return c;
    }

    private static Counts rollOver(Counts c, String today) {
        String day = isDateKey(today) ? today : todayKey();
        if (c == null) {
            c = new Counts();
            c.day = day;
            return c;
        }
        if (!day.equals(c.day)) {
            c.day = day;
            c.todayImpressions = 0;
            c.todayClicks = 0;
        }
        return c;
    }

    private static boolean isDateKey(String s) {
        return s != null && s.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}");
    }

    /** Non-negative count, or -1 when the text is not one. */
    private static long parseCount(String s) {
        try {
            long v = Long.parseLong(s.trim());
            return v < 0 ? -1 : v;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** Click rate for display, e.g. "点击率 4.2%"; "—" until the
     *  ad has been shown at least once (never invent a rate). */
    public static String clickRateText(long impressions, long clicks) {
        if (impressions <= 0) return "—";
        double rate = Math.max(0, clicks) * 100.0 / impressions;
        if (rate > 100) rate = 100;
        String num = String.format(java.util.Locale.ROOT, "%.1f", rate);
        if (num.endsWith(".0")) num = num.substring(0, num.length() - 2);
        return "点击率 " + num + "%";
    }

    /** One-line counts summary for the 「广告与收入」 page. */
    public static String countsSummaryText(Counts c) {
        if (c == null) c = parseCounts(null, null);
        return "今天展示 " + c.todayImpressions + " 次 · 点击 "
                + c.todayClicks + " 次（"
                + clickRateText(c.todayImpressions, c.todayClicks)
                + "）\n累计展示 " + c.totalImpressions + " 次 · 点击 "
                + c.totalClicks + " 次（"
                + clickRateText(c.totalImpressions, c.totalClicks)
                + "）";
    }

    /** Every beginner-facing string, for the banned-term scan. */
    public static List<String> allCopy() {
        List<String> out = new java.util.ArrayList<>();
        Ad house = defaultAd();
        out.add(house.title);
        out.add(house.body);
        out.add(house.contact);
        Counts sample = parseCounts("v1|2026-12-25|120|5|3400|96",
                "2026-12-25");
        out.add(countsSummaryText(sample));
        out.add(countsSummaryText(null));
        out.add(clickRateText(0, 0));
        out.add(clickRateText(120, 5));
        return out;
    }
}
