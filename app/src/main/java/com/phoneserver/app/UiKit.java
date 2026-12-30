package com.phoneserver.app;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.RippleDrawable;
import android.text.InputType;
import android.view.MotionEvent;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import com.phoneserver.app.core.HelpCore;
import com.phoneserver.app.core.HoloCore;
import com.phoneserver.app.core.I18nCore;
import com.phoneserver.app.core.QrCore;
import com.phoneserver.app.core.TextCore;
import com.phoneserver.app.core.UiPalette;

/**
 * Design system v4.1 — premium glassmorphism at low cost:
 * translucent gradient cards, highlight stroke, soft shadow and
 * large radii over a tinted gradient canvas with two static aurora
 * glows. Plain Drawables / one static canvas draw only — no
 * real-time full-screen blur, no per-frame work while scrolling.
 * Deep / light / follow-system themes and a limited accent set
 * (UiPalette), persisted in prefs; neutral display text, semantic
 * colors only as small status marks. Type follows UiPalette's
 * scale; labels wrap, never truncate. Long explanations fold
 * behind each card header's 「说明」toggle (HelpCore); status,
 * addresses and errors stay visible. Icons are single-color line
 * vectors in one stroke style; transitions 150-200ms.
 */
public final class UiKit {

    private UiKit() { }

    // ---- palette ----------------------------------------------------------

    public static final String PREF_THEME_MODE = "ui_theme_mode";
    public static final String PREF_ACCENT = "ui_accent_index";
    /** v4.1 stage 2: lightweight animations, user can turn off. */
    public static final String PREF_ANIMATIONS = "ui_animations_on";

    public static boolean animationsOn(Activity a) {
        return AppState.safeBoolean(a, PREF_ANIMATIONS, true);
    }

    public static void setAnimationsOn(Activity a, boolean on) {
        AppState.prefs(a).edit().putBoolean(PREF_ANIMATIONS, on)
                .apply();
    }

    public static final String PREF_LANG = "ui_language";
    public static String language(Activity a) {
        String saved = AppState.safeString(a, PREF_LANG, "");
        if (saved == null || saved.isEmpty()) {
            java.util.Locale loc = java.util.Locale.getDefault();
            saved = I18nCore.fromSystem(loc.getLanguage(), loc.getCountry());
        }
        I18nCore.setCurrent(saved);
        return I18nCore.current();
    }
    public static void setLanguage(Activity a, String code) {
        I18nCore.setCurrent(code);
        AppState.prefs(a).edit().putString(PREF_LANG, I18nCore.current()).apply();
    }
    public static int themeMode(Activity a) {
        return UiPalette.clampThemeMode(AppState.safeInt(a,
                PREF_THEME_MODE, UiPalette.THEME_DEFAULT));
    }

    public static void setThemeMode(Activity a, int mode) {
        AppState.prefs(a).edit().putInt(PREF_THEME_MODE,
                UiPalette.clampThemeMode(mode)).apply();
    }

    public static int accentIndex(Activity a) {
        return UiPalette.clampAccent(
                AppState.safeInt(a, PREF_ACCENT, 0));
    }

    public static void setAccentIndex(Activity a, int index) {
        AppState.prefs(a).edit().putInt(PREF_ACCENT,
                UiPalette.clampAccent(index)).apply();
    }

    /** v4.1: deep / light / follow-system, persisted. */
    public static boolean isDark(Activity a) {
        int night = a.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK;
        return UiPalette.resolveDark(themeMode(a),
                night == Configuration.UI_MODE_NIGHT_YES);
    }

    /** Apply the matching window/dialog theme before setContentView
        so dialogs follow the chosen mode, not only the system. */
    public static void applyAppTheme(Activity a) {
        a.setTheme(isDark(a) ? R.style.Theme_PhoneServer_Dark
                : R.style.Theme_PhoneServer_Light);
    }

    public static int bgTop(Activity a) {
        return isDark(a) ? UiPalette.DARK_BG_TOP : UiPalette.LIGHT_BG_TOP;
    }

    public static int bgBottom(Activity a) {
        return isDark(a) ? UiPalette.DARK_BG_BOTTOM : UiPalette.LIGHT_BG_BOTTOM;
    }

    public static int surface(Activity a) {
        return isDark(a) ? UiPalette.DARK_CARD : UiPalette.LIGHT_CARD;
    }

    public static int surfaceStrong(Activity a) {
        return surface(a);
    }

    /** Slightly recessed solid fill for help boxes / address rows. */
    public static int surfaceMuted(Activity a) {
        return isDark(a) ? UiPalette.DARK_INPUT_BG : UiPalette.LIGHT_INPUT_BG;
    }

    public static int stroke(Activity a) {
        return isDark(a) ? UiPalette.DARK_GLASS_STROKE
                : Color.argb(46, 90, 110, 140);
    }

    /** Filled primary color (white text on it in both modes). */
    public static int primaryFill(Activity a) {
        return UiPalette.accentFill(accentIndex(a));
    }

    public static int textPrimary(Activity a) {
        return isDark(a) ? UiPalette.DARK_TEXT : UiPalette.LIGHT_TEXT;
    }

    public static int textMuted(Activity a) {
        return isDark(a) ? UiPalette.DARK_MUTED : UiPalette.LIGHT_MUTED;
    }

    public static int accent(Activity a) {
        return UiPalette.accentText(accentIndex(a), isDark(a));
    }

    public static int accentBlue(Activity a) { return accent(a); }

    public static int accentViolet(Activity a) { return accent(a); }

    public static int success(Activity a) {
        return isDark(a) ? UiPalette.DARK_SUCCESS : UiPalette.LIGHT_SUCCESS;
    }

    public static int warning(Activity a) {
        return isDark(a) ? UiPalette.DARK_WARNING : UiPalette.LIGHT_WARNING;
    }

    public static int danger(Activity a) {
        return isDark(a) ? UiPalette.DARK_DANGER : UiPalette.LIGHT_DANGER;
    }

    /** Map legacy v1.2 colors onto the new palette so old call sites restyle. */
    public static int mapColor(Activity a, int color) {
        switch (color) {
            case 0xFF1B5E20: case 0xFF2E7D32: return success(a);
            case 0xFF1565C0: return accentBlue(a);
            case 0xFFB71C1C: return danger(a);
            case 0xFFEF6C00: return warning(a);
            case 0xFF6A1B9A: return accentViolet(a);
            case 0xFF333333: case 0xFF444444: return textPrimary(a);
            case 0xFF555555: case 0xFF666666: case 0xFF777777:
            case 0xFF888888: return textMuted(a);
            default:
                if (color == Color.DKGRAY || color == Color.GRAY) return textMuted(a);
                if (color == Color.BLACK) return textPrimary(a);
                return color;
        }
    }

    // ---- basics -----------------------------------------------------------

    public static int dp(Activity a, int v) {
        return (int) (v * a.getResources().getDisplayMetrics().density + 0.5f);
    }

    public static float dpF(Activity a, float v) {
        return v * a.getResources().getDisplayMetrics().density;
    }

    /** Strip leading emoji / symbols from legacy labels. Delegates to
        TextCore: v1.3 stripped every code point > 0x2500 and deleted all
        Chinese button/nav/card text on real phones. */
    public static String clean(String text) {
        String t = TextCore.cleanLabel(text);
        // v6.1: short verbs / titles everywhere a label renders.
        switch (t) {
            case "启动服务器": return "启动";
            case "停止服务器": return "停止";
            case "重启服务器": return "重启";
            case "查看网站详细信息": return "网站详情";
            case "立即开始智能诊断": return "智能诊断";
            case "当前服务器正在正常运行": return "运行中";
            case "服务器正在运行": return "运行中";
            case "服务器已停止": return "已停止";
            case "返回工作台": return "返回";
            case "发送并诊断": return "发送";
            case "清空对话": return "清空";
            case "生成安全体检报告": return "安全报告";
            case "全面体检 + AI 补充": return "全面体检";
            case "分析当前源码": return "分析源码";
            case "查看部署计划": return "部署计划";
            case "授权并执行计划": return "授权执行";
            case "AI 编辑源码（改功能 / 设计）": return "AI 改源码";
            case "立即巡检": return "巡检";
            case "查看备份/恢复": return "备份恢复";
            case "保存并立即同步": return "保存同步";
            case "导入替换当前数据库（文件或 SQL）": return "导入数据库";
            default: return I18nCore.t(t);
        }
    }
    public static String tr(String t){return I18nCore.t(t);}

    public static TextView label(Activity a, String text, float size,
                                 boolean bold, int color) {
        TextView tv = new TextView(a);
        tv.setText(clean(text));
        // v2.5: strict type scale + neutral letters. Semantic/legacy
        // hues never render as text; status color lives in dots.
        tv.setTextSize(UiPalette.normalizeTextSize(size));
        tv.setTextColor(neutralTextColor(a, color));
        tv.setLineSpacing(0, 1.25f);
        tv.setLetterSpacing(0f);
        // v4.1: text wraps, never truncates or overflows sideways.
        tv.setSingleLine(false);
        tv.setEllipsize(null);
        if (bold) {
            tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        }
        return tv;
    }

    /** Map any requested text color to neutral primary/muted/white. */
    public static int neutralTextColor(Activity a, int color) {
        int c = mapColor(a, color);
        if (c == textMuted(a)) return c;
        if (c == Color.WHITE || Color.alpha(c) < 255
                && Color.red(c) > 200 && Color.green(c) > 200
                && Color.blue(c) > 200) {
            // Legacy white-on-hero text: hero is a plain card now.
            return textPrimary(a);
        }
        return textPrimary(a);
    }

    /** Only touch the TextView when text actually changed: setText with the
        same value still triggers a full relayout of the scrolling page. */
    public static void setTextIfChanged(TextView tv, String text) {
        if (tv == null) return;
        String shown = text == null ? null : I18nCore.t(text);
        CharSequence cur = tv.getText();
        if (cur == null ? shown != null : !cur.toString().equals(shown)) {
            tv.setText(shown);
        }
    }

    public static TextView hint(Activity a, String text) {
        TextView tv = label(a, text, UiPalette.TEXT_AUX, false, textMuted(a));
        tv.setPadding(0, dp(a, 6), 0, 0);
        tv.setLineSpacing(0, 1.3f);
        return tv;
    }

    /** setTextColor also invalidates; skip when unchanged (ticker). */
    public static void setTextColorIfChanged(TextView tv, int color) {
        if (tv != null && tv.getCurrentTextColor() != color) {
            tv.setTextColor(color);
        }
    }

    // ---- surfaces ---------------------------------------------------------

    /** Glass card/button surface: translucent vertical gradient
        with a highlight stroke. The canvas behind is static, so
        alpha blending stays cheap while scrolling. */
    public static GradientDrawable glass(Activity a, int radiusDp) {
        boolean dark = isDark(a);
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                dark ? new int[]{UiPalette.DARK_GLASS_TOP,
                        UiPalette.DARK_GLASS_BOTTOM}
                     : new int[]{UiPalette.LIGHT_GLASS_TOP,
                        UiPalette.LIGHT_GLASS_BOTTOM});
        g.setCornerRadius(dp(a, radiusDp));
        g.setStroke(Math.max(1, dp(a, 1)), stroke(a));
        return g;
    }

    /** Stronger glass for hero / brand surfaces. */
    public static GradientDrawable glassStrong(Activity a, int radiusDp) {
        boolean dark = isDark(a);
        int top = dark ? 0xCC24334A : 0xF2FFFFFF;
        int bottom = dark ? 0xB3141F30 : 0xD9EAF1F8;
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{top, bottom});
        g.setCornerRadius(dp(a, radiusDp));
        g.setStroke(Math.max(1, dp(a, 1)), stroke(a));
        return g;
    }

    public static GradientDrawable solid(int color, float radiusPx) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(radiusPx);
        return g;
    }

    /** Gradient surface from color stops. */
    public static GradientDrawable gradient(int[] colors, float radiusPx) {
        if (colors == null || colors.length == 0) {
            return solid(Color.GRAY, radiusPx);
        }
        if (colors.length == 1) return solid(colors[0], radiusPx);
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM, colors);
        g.setCornerRadius(radiusPx);
        return g;
    }

    public static int[] accentGradient(Activity a) {
        return UiPalette.accentGradient(accentIndex(a));
    }

    /** Full-screen canvas: vertical gradient plus two static aurora
        glows (accent + cool blue). Drawn once per resize; no
        animation, no blur, nothing on the scroll path. */
    public static View backgroundView(final Activity a) {
        View v = new View(a) {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            @Override protected void onDraw(Canvas c) {
                int w = getWidth(), h = getHeight();
                if (w <= 0 || h <= 0) return;
                boolean dark = isDark(a);
                paint.setShader(new android.graphics.LinearGradient(
                        0, 0, 0, h, bgTop(a), bgBottom(a),
                        android.graphics.Shader.TileMode.CLAMP));
                c.drawRect(0, 0, w, h, paint);
                paint.setShader(null);
                int acc = accent(a);
                glow(c, w * 0.88f, h * 0.06f, w * 0.75f,
                        Color.argb(dark ? 52 : 34, Color.red(acc),
                                Color.green(acc), Color.blue(acc)));
                glow(c, w * 0.05f, h * 0.42f, w * 0.65f,
                        Color.argb(dark ? 34 : 24, 64, 120, 220));
                glow(c, w * 0.72f, h * 0.96f, w * 0.7f,
                        Color.argb(dark ? 26 : 18, 120, 80, 220));
            }
            private void glow(Canvas c, float cx, float cy, float r,
                              int color) {
                paint.setShader(new android.graphics.RadialGradient(
                        cx, cy, Math.max(1f, r), color,
                        Color.TRANSPARENT,
                        android.graphics.Shader.TileMode.CLAMP));
                c.drawCircle(cx, cy, r, paint);
                paint.setShader(null);
            }
        };
        v.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        return v;
    }

    /** Per-card header state for the folded-help system. */
    private static final class CardMeta {
        LinearLayout head;
        LinearLayout helpBox;
        TextView arrow;
        ValueAnimator animator;
        boolean expanded;
    }

    public static LinearLayout card(Activity a, LinearLayout parent, String title) {
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(a, UiPalette.CARD_PADDING_DP), dp(a, UiPalette.CARD_PADDING_DP), dp(a, UiPalette.CARD_PADDING_DP), dp(a, UiPalette.CARD_PADDING_DP));
        card.setBackground(glass(a, UiPalette.CARD_RADIUS_DP));
        card.setElevation(dp(a, 2));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(a, UiPalette.CARD_SPACING_DP);
        card.setLayoutParams(lp);
        CardMeta meta = new CardMeta();
        card.setTag(meta);
        String t = clean(title);
        if (!t.isEmpty()) {
            LinearLayout head = new LinearLayout(a);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);
            TextView titleTv = label(a, t, UiPalette.TEXT_CARD_TITLE,
                    true, textPrimary(a));
            titleTv.setLayoutParams(new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            head.addView(titleTv);
            meta.head = head;
            card.addView(head);
        }
        parent.addView(card);
        return card;
    }

    /**
     * Fold a long explanation behind the card header's 「说明」toggle.
     * Default collapsed; expanded state remembered per id. The card
     * keeps only title + status + key buttons until the user asks.
     */
    public static void help(Activity a, LinearLayout card, String id,
                            String text) {
        attachHelp(a, card, id, null, text);
    }

    /** Risk text: one short reminder stays visible, detail folds. */
    public static void riskHelp(Activity a, LinearLayout card, String id,
                                String shortLine, String detail) {
        attachHelp(a, card, id, shortLine, detail);
    }

    private static void attachHelp(final Activity a, final LinearLayout card,
                                   final String id, String shortLine,
                                   String text) {
        CardMeta meta = card.getTag() instanceof CardMeta
                ? (CardMeta) card.getTag() : null;
        if (meta == null || meta.head == null) {
            // No header to hang the toggle on: show it rather than
            // silently dropping information.
            card.addView(hint(a, text));
            return;
        }
        if (meta.helpBox != null) {
            // Second explanation on the same card joins the same box:
            // one toggle per card, always.
            TextView more = hint(a, text);
            more.setPadding(0, dp(a, 10), 0, 0);
            meta.helpBox.addView(more);
            return;
        }
        meta.expanded = AppState.safeBoolean(a, HelpCore.prefKey(id),
                HelpCore.defaultExpanded(id));

        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(a, 12), dp(a, 10), dp(a, 12), dp(a, 10));
        GradientDrawable boxBg = glass(a, UiPalette.BUTTON_RADIUS_DP);
        boxBg.setStroke(Math.max(1, dp(a, 1) / 2), stroke(a));
        box.setBackground(boxBg);
        LinearLayout.LayoutParams boxLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        boxLp.topMargin = dp(a, 10);
        box.setLayoutParams(boxLp);
        TextView body = hint(a, text);
        body.setPadding(0, 0, 0, 0);
        box.addView(body);
        box.setVisibility(meta.expanded ? View.VISIBLE : View.GONE);
        meta.helpBox = box;

        int insertAt = 1; // right under the header
        if (shortLine != null && !shortLine.isEmpty()) {
            TextView warn = label(a, shortLine, 13f, false, textMuted(a));
            warn.setPadding(0, dp(a, 8), 0, 0);
            card.addView(warn, insertAt);
            insertAt++;
        }
        card.addView(box, insertAt);

        // 「说明 ⌄」pill in the header, arrow rotates on toggle.
        LinearLayout toggle = new LinearLayout(a);
        toggle.setOrientation(LinearLayout.HORIZONTAL);
        toggle.setGravity(Gravity.CENTER);
        toggle.setPadding(dp(a, 10), dp(a, 4), dp(a, 8), dp(a, 4));
        toggle.setMinimumHeight(dp(a, 36));
        GradientDrawable pill = glass(a, 999);
        pill.setStroke(Math.max(1, dp(a, 1) / 2), stroke(a));
        if (Build.VERSION.SDK_INT >= 23) {
            toggle.setBackground(new RippleDrawable(
                    ColorStateList.valueOf(Color.argb(isDark(a) ? 50 : 30, 128, 128, 128)),
                    pill, null));
        } else {
            toggle.setBackground(pill);
        }
        toggle.setClickable(true);
        toggle.setFocusable(true);
        TextView toggleLabel = label(a, "说明", 12.5f, false, textMuted(a));
        toggle.addView(toggleLabel);
        TextView arrow = label(a, "⌄", 13f, false, textMuted(a));
        LinearLayout.LayoutParams arrowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        arrowLp.leftMargin = dp(a, 3);
        arrow.setLayoutParams(arrowLp);
        arrow.setRotation(meta.expanded ? 180f : 0f);
        toggle.addView(arrow);
        meta.arrow = arrow;
        toggle.setContentDescription(meta.expanded ? "收起说明" : "展开说明");
        toggle.setOnClickListener(v -> {
            boolean target = !meta.expanded;
            meta.expanded = target;
            AppState.prefs(a).edit()
                    .putBoolean(HelpCore.prefKey(id), target).apply();
            toggle.setContentDescription(target ? "收起说明" : "展开说明");
            animateHelp(a, card, meta, target);
        });
        meta.head.addView(toggle);
    }

    /** 180ms height+alpha, interruptible from the current position,
        hardware layer only while animating. Scrolling stays live:
        the animator never consumes touches. */
    private static void animateHelp(Activity a, LinearLayout card,
                                    CardMeta meta, boolean expand) {
        LinearLayout box = meta.helpBox;
        if (meta.animator != null) meta.animator.cancel();
        if (meta.arrow != null) {
            meta.arrow.animate().cancel();
            meta.arrow.animate().rotation(expand ? 180f : 0f)
                    .setDuration(180)
                    .setInterpolator(new DecelerateInterpolator()).start();
        }
        int width = card.getWidth() - card.getPaddingLeft()
                - card.getPaddingRight();
        if (width <= 0) {
            box.setVisibility(expand ? View.VISIBLE : View.GONE);
            box.setAlpha(1f);
            return;
        }
        int fromH = box.getVisibility() == View.VISIBLE ? box.getHeight() : 0;
        float fromA = box.getVisibility() == View.VISIBLE ? box.getAlpha() : 0f;
        box.setVisibility(View.VISIBLE);
        box.measure(View.MeasureSpec.makeMeasureSpec(width,
                        View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0,
                        View.MeasureSpec.UNSPECIFIED));
        int fullH = box.getMeasuredHeight();
        final int toH = expand ? fullH : 0;
        final float toA = expand ? 1f : 0f;
        box.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(180);
        anim.setInterpolator(new DecelerateInterpolator(1.4f));
        anim.addUpdateListener(an -> {
            float f = (Float) an.getAnimatedValue();
            ViewGroup.LayoutParams lp = box.getLayoutParams();
            lp.height = Math.round(fromH + (toH - fromH) * f);
            box.setLayoutParams(lp);
            box.setAlpha(fromA + (toA - fromA) * f);
        });
        anim.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(
                    android.animation.Animator animation) {
                if (meta.animator == anim) meta.animator = null;
                ViewGroup.LayoutParams lp = box.getLayoutParams();
                lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                box.setLayoutParams(lp);
                box.setAlpha(1f);
                box.setLayerType(View.LAYER_TYPE_NONE, null);
                if (!expand && !meta.expanded) box.setVisibility(View.GONE);
            }

            @Override public void onAnimationCancel(
                    android.animation.Animator animation) {
                box.setLayerType(View.LAYER_TYPE_NONE, null);
            }
        });
        meta.animator = anim;
        anim.start();
    }

    /** Status pill badge (未开启 / 运行中 / 已开启 …). */
    public static TextView statusBadge(Activity a, String text, int color) {
        TextView tv = chip(a, text, color);
        tv.setTextSize(UiPalette.TEXT_AUX);
        return tv;
    }

    public static void setBadge(Activity a, TextView badge, String text,
                                int color) {
        if (badge == null) return;
        setTextIfChanged(badge, text);
        // Neutral badge; status color is carried by the dot beside it.
        badge.setTextColor(textPrimary(a));
        GradientDrawable g = glass(a, 999);
        badge.setBackground(g);
    }

    /** Address row styling: monospace, recessed solid fill, selectable. */
    public static void styleAddress(Activity a, TextView tv) {
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextSize(13.5f);
        tv.setTextColor(textPrimary(a));
        tv.setPadding(dp(a, 12), dp(a, 10), dp(a, 12), dp(a, 10));
        GradientDrawable g = glass(a, 14);
        tv.setBackground(g);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(a, 6);
        tv.setLayoutParams(lp);
    }

    /** Horizontal row. Buttons added to it share the width equally
        (weight 1 each) so 2–5 Chinese labels fit without clipping —
        with wrap-content widths the last button fell off the screen
        once button text became visible again in v1.3.2. */
    public static LinearLayout row(final Activity a) {
        LinearLayout r = new LinearLayout(a) {
            @Override public void addView(View child, int index,
                                          ViewGroup.LayoutParams params) {
                super.addView(child, index, params);
                equalizeButtons(a, this);
            }
        };
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(a, 8);
        r.setLayoutParams(lp);
        return r;
    }

    private static void equalizeButtons(Activity a, LinearLayout row) {
        int buttons = 0;
        for (int i = 0; i < row.getChildCount(); i++) {
            if (row.getChildAt(i) instanceof Button) buttons++;
        }
        if (buttons == 0) return;
        int seen = 0;
        for (int i = 0; i < row.getChildCount(); i++) {
            View child = row.getChildAt(i);
            if (!(child instanceof Button)) continue;
            seen++;
            Button b = (Button) child;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.topMargin = dp(a, 4);
            lp.bottomMargin = dp(a, 4);
            lp.rightMargin = seen < buttons ? dp(a, 8) : 0;
            b.setLayoutParams(lp);
            if (buttons >= 4) {
                b.setTextSize(12.5f);
                b.setPadding(dp(a, 4), dp(a, 8), dp(a, 4), dp(a, 8));
            } else if (buttons == 3) {
                b.setTextSize(13.5f);
                b.setPadding(dp(a, 6), dp(a, 8), dp(a, 6), dp(a, 8));
            }
        }
    }

    // ---- buttons ----------------------------------------------------------

    /** Small press-in on touch, on top of the ripple. Never consumes
        the event; honours the system "remove animations" setting. */
    public static void pressable(final View v) {
        v.setOnTouchListener((view, e) -> {
            if (view.getContext() instanceof Activity
                    && !animationsOn((Activity) view.getContext())) {
                return false;
            }
            int act = e.getActionMasked();
            if (act == android.view.MotionEvent.ACTION_DOWN && view.isEnabled()) {
                view.animate().scaleX(0.96f).scaleY(0.96f).setDuration(80).start();
            } else if (act == android.view.MotionEvent.ACTION_UP
                    || act == android.view.MotionEvent.ACTION_CANCEL) {
                view.animate().scaleX(1f).scaleY(1f).setDuration(120).start();
            }
            return false;
        });
    }

    /** Text color that stays readable when a button is disabled. */
    private static ColorStateList buttonTextColors(int enabled, int disabled) {
        return new ColorStateList(
                new int[][]{{-android.R.attr.state_enabled}, {}},
                new int[]{disabled, enabled});
    }

    /** Primary action: accent gradient, white 15sp semibold text,
        16dp radius, soft shadow. Legacy bgColor is ignored — every
        primary action shares the chosen accent. */
    public static Button bigButton(Activity a, String text, int bgColor) {
        Button b = new Button(a);
        b.setText(clean(text));
        b.setTextSize(15f);
        b.setTextColor(buttonTextColors(Color.WHITE,
                Color.argb(220, 255, 255, 255)));
        b.setAllCaps(false);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        b.setLetterSpacing(0f);
        b.setStateListAnimator(null);
        GradientDrawable bg = gradient(accentGradient(a), dp(a, UiPalette.BUTTON_RADIUS_DP));
        bg.setStroke(Math.max(1, dp(a, 1)),
                Color.argb(90, 255, 255, 255));
        if (Build.VERSION.SDK_INT >= 23) {
            b.setBackground(new RippleDrawable(
                    ColorStateList.valueOf(Color.argb(50, 255, 255, 255)),
                    bg, null));
        } else {
            b.setBackground(bg);
        }
        b.setElevation(dp(a, 3));
        // v4.0.0: labels wrap, never clip (large font scale).
        b.setSingleLine(false);
        b.setEllipsize(null);
        b.setMinHeight(dp(a, UiPalette.BUTTON_HEIGHT_DP));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(a, 14);
        b.setLayoutParams(lp);
        pressable(b);
        return b;
    }

    /** Full-width secondary action: flat card surface, hairline
        stroke, neutral semibold text. Used for the persistent
        easy-mode upload entry so it stays prominent without
        competing with the one primary button (v2.5 palette). */
    public static Button secondaryBigButton(Activity a, String text) {
        Button b = new Button(a);
        b.setText(clean(text));
        b.setTextSize(15f);
        b.setTextColor(buttonTextColors(textPrimary(a), textMuted(a)));
        b.setAllCaps(false);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        b.setLetterSpacing(0f);
        b.setStateListAnimator(null);
        GradientDrawable bg = glass(a, 16);
        if (Build.VERSION.SDK_INT >= 23) {
            b.setBackground(new RippleDrawable(
                    ColorStateList.valueOf(Color.argb(
                            isDark(a) ? 50 : 30, 128, 128, 128)), bg, null));
        } else {
            b.setBackground(bg);
        }
        b.setElevation(0);
        b.setSingleLine(false);
        b.setEllipsize(null);
        b.setMinHeight(dp(a, UiPalette.BUTTON_HEIGHT_DP));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(a, 10);
        b.setLayoutParams(lp);
        pressable(b);
        return b;
    }

    /** Ghost / chip button: glass pill, hairline stroke, ripple, press
        scale. Text is textPrimary on a near-white (light) / translucent
        dark (dark) pill; disabled falls back to textMuted — both pairs
        are contrast-tested in UiPalette. */
    public static Button smallButton(Activity a, String text) {
        Button b = new Button(a);
        b.setText(clean(text));
        b.setTextSize(14f);
        b.setTextColor(buttonTextColors(textPrimary(a), textMuted(a)));
        b.setAllCaps(false);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        b.setStateListAnimator(null);
        // v4.0.0: every small button wraps instead of truncating.
        b.setSingleLine(false);
        b.setEllipsize(null);
        b.setMinHeight(dp(a, 44));
        b.setPadding(dp(a, 12), dp(a, 8), dp(a, 12), dp(a, 8));
        GradientDrawable bg = glass(a, 14);
        if (Build.VERSION.SDK_INT >= 23) {
            b.setBackground(new RippleDrawable(
                    ColorStateList.valueOf(Color.argb(
                            isDark(a) ? 50 : 30, 128, 128, 128)), bg, null));
        } else {
            b.setBackground(bg);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(a, 8);
        lp.topMargin = dp(a, 4);
        lp.bottomMargin = dp(a, 4);
        b.setLayoutParams(lp);
        pressable(b);
        return b;
    }

    /** Mark a chip button as the selected option (segmented control). */
    public static void setChipSelected(Activity a, Button b, boolean selected) {
        if (Boolean.valueOf(selected).equals(b.getTag())) return;
        b.setTag(Boolean.valueOf(selected));
        if (selected) {
            b.setBackground(gradient(accentGradient(a), dp(a, UiPalette.BUTTON_RADIUS_DP)));
            b.setTextColor(buttonTextColors(Color.WHITE,
                    Color.argb(235, 255, 255, 255)));
            b.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        } else {
            b.setBackground(glass(a, 12));
            b.setTextColor(buttonTextColors(textPrimary(a), textMuted(a)));
            b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        }
    }

    /** Small neutral badge. The color argument is accepted for call
        sites but no longer tints text or fill (status dots carry it). */
    public static TextView chip(Activity a, String text, int color) {
        TextView tv = label(a, text, 12, false, textPrimary(a));
        tv.setPadding(dp(a, 8), dp(a, 3), dp(a, 8), dp(a, 3));
        tv.setBackground(glass(a, 999));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(a, 8);
        tv.setLayoutParams(lp);
        return tv;
    }

    // ---- inputs & switches --------------------------------------------------

    public static void styleInput(final Activity a, final EditText et) {
        et.setTextColor(textPrimary(a));
        et.setHintTextColor(textMuted(a));
        et.setTextSize(14.5f);
        et.setPadding(dp(a, 12), dp(a, 11), dp(a, 12), dp(a, 11));
        et.setBackground(inputBg(a, false));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(a, 8);
        lp.bottomMargin = dp(a, 12);
        et.setLayoutParams(lp);
        et.setOnFocusChangeListener((v, hasFocus) ->
                et.setBackground(inputBg(a, hasFocus)));
    }

    /**
     * v6.2.1: show/hide eye inside every secret field (domain
     * Token, database password, AI key, WebDAV/FTP/SMTP password,
     * access passwords, app-lock and move passwords). Hidden by
     * default. When the field is empty and a saved value exists,
     * tapping the eye decrypts the saved value into the field;
     * hiding again clears it back to empty (留空不改) when
     * clearOnHide, unless the user edited it. Fields whose save
     * treats empty as delete (database env) pass clearOnHide=false
     * and keep the masked value. The value is never logged.
     */
    public static void addSecretEye(final Activity a, final EditText et,
            final java.util.function.Supplier<String> saved,
            final boolean clearOnHide) {
        et.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        final Drawable eye = a.getDrawable(android.R.drawable.ic_menu_view);
        if (eye == null) return;
        eye.mutate();
        final int size = dp(a, 24);
        eye.setBounds(0, 0, size, size);
        eye.setTint(textMuted(a));
        et.setCompoundDrawablesRelative(null, null, eye, null);
        et.setCompoundDrawablePadding(dp(a, 8));
        et.setPadding(et.getPaddingLeft(), et.getPaddingTop(),
                Math.max(et.getPaddingRight(), dp(a, 12)),
                et.getPaddingBottom());
        final boolean[] shown = {false};
        final boolean[] fromSaved = {false};
        et.setOnTouchListener((v, ev) -> {
            if (ev.getAction() != MotionEvent.ACTION_UP) return false;
            boolean rtl = et.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
            float x = ev.getX();
            boolean onEye = rtl
                    ? x <= et.getPaddingLeft() + size + dp(a, 16)
                    : x >= et.getWidth() - et.getPaddingRight()
                            - size - dp(a, 16);
            if (!onEye) return false;
            Typeface face = et.getTypeface();
            if (!shown[0]) {
                if (et.getText().toString().isEmpty() && saved != null) {
                    String v0 = saved.get();
                    if (v0 != null && !v0.isEmpty()) {
                        et.setText(v0);
                        fromSaved[0] = true;
                    }
                }
                et.setInputType(InputType.TYPE_CLASS_TEXT
                        | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
                shown[0] = true;
                eye.setTint(accent(a));
                et.setContentDescription("隐藏已保存的密钥");
            } else {
                et.setInputType(InputType.TYPE_CLASS_TEXT
                        | InputType.TYPE_TEXT_VARIATION_PASSWORD);
                shown[0] = false;
                eye.setTint(textMuted(a));
                et.setContentDescription("显示已保存的密钥");
                if (clearOnHide && fromSaved[0] && saved != null) {
                    String v0 = saved.get();
                    if (v0 != null && et.getText().toString().equals(v0)) {
                        et.setText("");
                    }
                    fromSaved[0] = false;
                }
            }
            et.setCompoundDrawablesRelative(null, null, eye, null);
            if (face != null) et.setTypeface(face);
            et.setSelection(et.getText().length());
            v.performClick();
            return true;
        });
    }

    public static void addSecretEye(Activity a, EditText et,
            java.util.function.Supplier<String> saved) {
        addSecretEye(a, et, saved, true);
    }

    /** Eye for a field with no saved value to reveal (new password). */
    public static void addSecretEye(Activity a, EditText et) {
        addSecretEye(a, et, null, true);
    }

    private static GradientDrawable inputBg(Activity a, boolean focused) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(isDark(a) ? UiPalette.DARK_INPUT_BG
                : UiPalette.LIGHT_INPUT_BG);
        g.setCornerRadius(dp(a, 14));
        g.setStroke(Math.max(1, dp(a, focused ? 2 : 1) / (focused ? 1 : 2)),
                focused ? accent(a) : stroke(a));
        return g;
    }

    public static void styleSwitch(Activity a, Switch sw) {
        sw.setTextColor(buttonTextColors(textPrimary(a), textMuted(a)));
        sw.setTextSize(14.5f);
        sw.setPadding(0, dp(a, 10), 0, dp(a, 10));
        sw.setMinHeight(dp(a, 48));
        int[][] states = {{android.R.attr.state_checked}, {}};
        sw.setThumbTintList(new ColorStateList(states,
                new int[]{Color.WHITE,
                        isDark(a) ? Color.parseColor("#C9C9CC")
                                : Color.parseColor("#8E8E93")}));
        sw.setTrackTintList(new ColorStateList(states,
                new int[]{primaryFill(a),
                        isDark(a) ? Color.argb(70, 255, 255, 255)
                                : Color.argb(50, 0, 0, 0)}));
    }

    /** Restyle every EditText / Switch in a built tree (legacy pages). */
    public static void styleTree(Activity a, View root) {
        if (root instanceof EditText) styleInput(a, (EditText) root);
        else if (root instanceof Switch) styleSwitch(a, (Switch) root);
        if (root instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) root;
            for (int i = 0; i < g.getChildCount(); i++) styleTree(a, g.getChildAt(i));
        }
    }

    // ---- animation ----------------------------------------------------------

    /** Page switch: 120ms alpha only, no child walk, no translation.
        Scroll position is reset by the caller before this runs, so
        content is already in place on the first frame. */
    public static void animateIn(ViewGroup container) {
        if (container.getContext() instanceof Activity
                && !animationsOn((Activity) container.getContext())) {
            container.animate().cancel();
            container.setAlpha(1f);
            container.setTranslationY(0f);
            return;
        }
        container.animate().cancel();
        container.setTranslationY(0f);
        container.setAlpha(0.85f);
        container.animate().alpha(1f).setStartDelay(0).setDuration(150)
                .setInterpolator(new DecelerateInterpolator())
                .withEndAction(() -> container.setAlpha(1f)).start();
    }

    public static void fadeSwap(final View v) {
        if (v.getContext() instanceof Activity
                && !animationsOn((Activity) v.getContext())) {
            v.animate().cancel();
            v.setAlpha(1f);
            return;
        }
        v.animate().cancel();
        v.setAlpha(0f);
        v.animate().alpha(1f).setDuration(150)
                .setInterpolator(new DecelerateInterpolator()).start();
    }

    // ---- icons (hand-drawn vectors, stroke style) ---------------------------

    public static final int ICON_SERVER = 0;
    public static final int ICON_GLOBE = 1;
    public static final int ICON_DATABASE = 2;
    public static final int ICON_LINK = 3;
    public static final int ICON_LOGS = 4;
    public static final int ICON_UPLOAD = 5;
    public static final int ICON_PLAY = 6;
    public static final int ICON_STOP = 7;
    public static final int ICON_COPY = 8;
    public static final int ICON_SHARE = 9;
    public static final int ICON_QR = 10;
    public static final int ICON_CHECK = 11;
    public static final int ICON_SHIELD = 12;
    public static final int ICON_WIFI = 13;
    public static final int ICON_BOLT = 14;
    public static final int ICON_FOLDER = 15;
    public static final int ICON_REFRESH = 16;
    public static final int ICON_PHONE_SERVER = 17; // v2.5.7 launcher glyph
    public static final int ICON_BACK = 18; // v2.5.9 admin toolbar
    public static final int ICON_EXTERNAL = 19; // v2.5.9 open in browser
    public static final int ICON_BELL = 20;     // v4.1 notifications
    public static final int ICON_SETTINGS = 21; // v4.1 settings gear
    public static final int ICON_ACTIVITY = 23; // server activity
    public static final int ICON_GRID = 24;     // v4.1 workbench tab
    public static final int ICON_USER = 25;     // v4.1 mine tab
    public static final int ICON_SPARK = 26;    // v4.1 AI butler
    public static final int ICON_CHEVRON = 27;  // v4.1 expand/collapse

    /**
     * Compact 48dp toolbar icon button (v2.5.9): the admin WebView
     * bar used full text smallButtons, which squeezed the title and,
     * with no status-bar inset, overlapped the clock/battery on the
     * user's phone. Icon + contentDescription keeps it accessible
     * without eating horizontal space.
     */
    public static FrameLayout iconButton(Activity a, int iconType,
                                         String description) {
        FrameLayout btn = new FrameLayout(a);
        btn.setLayoutParams(new LinearLayout.LayoutParams(dp(a, 48), dp(a, 48)));
        btn.setContentDescription(description);
        btn.setClickable(true);
        btn.setFocusable(true);
        GradientDrawable mask = new GradientDrawable();
        mask.setColor(Color.WHITE);
        mask.setCornerRadius(dp(a, 24));
        if (Build.VERSION.SDK_INT >= 23) {
            btn.setBackground(new RippleDrawable(
                    ColorStateList.valueOf(Color.argb(
                            isDark(a) ? 60 : 36, 128, 128, 128)),
                    null, mask));
        }
        IconView iv = icon(a, iconType, 24, textPrimary(a));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                dp(a, 24), dp(a, 24), Gravity.CENTER);
        iv.setLayoutParams(lp);
        btn.addView(iv);
        return btn;
    }

    /**
     * Edge-to-edge with stable-inset padding (targetSdk 35 enforces
     * edge-to-edge; every full-screen Activity must pad content or
     * it draws under the status/navigation bars). Same approach as
     * MainActivity: stable insets for top/sides, max(nav, IME) for
     * the bottom so inputs are not hidden behind the keyboard.
     */
    public static void applyEdgeToEdge(Activity a, View root) {
        a.getWindow().setStatusBarColor(Color.TRANSPARENT);
        a.getWindow().setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 30) {
            a.getWindow().setDecorFitsSystemWindows(false);
        } else {
            a.getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
        int barFlags = isDark(a) ? 0
                : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        a.getWindow().getDecorView().setSystemUiVisibility(
                a.getWindow().getDecorView().getSystemUiVisibility()
                        | barFlags);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int bottom = Math.max(insets.getStableInsetBottom(),
                    insets.getSystemWindowInsetBottom());
            v.setPadding(insets.getStableInsetLeft(),
                    insets.getStableInsetTop(),
                    insets.getStableInsetRight(), bottom);
            return insets;
        });
        root.requestApplyInsets();
    }

    public static IconView icon(Activity a, int type, int sizeDp, int color) {
        IconView iv = new IconView(a, type, color);
        iv.setLayoutParams(new LinearLayout.LayoutParams(dp(a, sizeDp), dp(a, sizeDp)));
        return iv;
    }

    public static final class IconView extends View {
        private int type;
        private int color;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        IconView(Activity a, int type, int color) {
            super(a);
            this.type = type;
            this.color = color;
        }

        public void setIcon(int type, int color) {
            this.type = type;
            this.color = color;
            invalidate();
        }

        public void setColor(int color) {
            this.color = color;
            invalidate();
        }

        @Override protected void onDraw(Canvas c) {
            float s = Math.min(getWidth(), getHeight());
            if (s <= 0) return;
            float u = s / 24f; // design grid 24
            paint.setColor(color);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.7f * u);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            Path p = new Path();
            switch (type) {
                case ICON_SERVER:
                    rr(c, 3.5f, 4f, 20.5f, 10f, 2f, u);
                    rr(c, 3.5f, 14f, 20.5f, 20f, 2f, u);
                    dot(c, 7f, 7f, u); dot(c, 7f, 17f, u);
                    line(c, 11f, 7f, 17f, 7f, u); line(c, 11f, 17f, 17f, 17f, u);
                    break;
                case ICON_GLOBE:
                    c.drawCircle(12 * u, 12 * u, 8.5f * u, paint);
                    c.drawOval(new RectF(8f * u, 3.5f * u, 16f * u, 20.5f * u), paint);
                    line(c, 3.8f, 9f, 20.2f, 9f, u);
                    line(c, 3.8f, 15f, 20.2f, 15f, u);
                    break;
                case ICON_DATABASE:
                    c.drawOval(new RectF(4f * u, 3.5f * u, 20f * u, 8.5f * u), paint);
                    p.moveTo(4f * u, 6f * u); p.lineTo(4f * u, 18f * u);
                    p.arcTo(new RectF(4f * u, 15.5f * u, 20f * u, 20.5f * u), 180, -180);
                    p.lineTo(20f * u, 6f * u);
                    c.drawPath(p, paint);
                    p.reset();
                    p.moveTo(4f * u, 12f * u);
                    p.arcTo(new RectF(4f * u, 9.5f * u, 20f * u, 14.5f * u), 180, -180);
                    c.drawPath(p, paint);
                    break;
                case ICON_LINK:
                    p.moveTo(10f * u, 14f * u); p.lineTo(14f * u, 10f * u);
                    c.drawPath(p, paint); p.reset();
                    p.moveTo(11.5f * u, 6.5f * u); p.lineTo(13.5f * u, 4.5f * u);
                    p.arcTo(new RectF(11f * u, 2.5f * u, 21.5f * u, 13f * u), -135, 180);
                    p.lineTo(17.5f * u, 12.5f * u);
                    c.drawPath(p, paint); p.reset();
                    p.moveTo(12.5f * u, 17.5f * u); p.lineTo(10.5f * u, 19.5f * u);
                    p.arcTo(new RectF(2.5f * u, 11f * u, 13f * u, 21.5f * u), 45, 180);
                    p.lineTo(6.5f * u, 11.5f * u);
                    c.drawPath(p, paint);
                    break;
                case ICON_LOGS:
                    p.moveTo(6f * u, 3.5f * u); p.lineTo(15f * u, 3.5f * u);
                    p.lineTo(18.5f * u, 7f * u); p.lineTo(18.5f * u, 20.5f * u);
                    p.lineTo(6f * u, 20.5f * u); p.close();
                    c.drawPath(p, paint);
                    line(c, 9f, 11f, 15.5f, 11f, u);
                    line(c, 9f, 14.5f, 15.5f, 14.5f, u);
                    line(c, 9f, 18f, 13f, 18f, u);
                    break;
                case ICON_UPLOAD:
                    line(c, 12f, 16f, 12f, 5f, u);
                    p.moveTo(6.5f * u, 10f * u); p.lineTo(12f * u, 4.5f * u);
                    p.lineTo(17.5f * u, 10f * u);
                    c.drawPath(p, paint);
                    p.reset();
                    p.moveTo(4.5f * u, 16f * u); p.lineTo(4.5f * u, 19f * u);
                    p.quadTo(4.5f * u, 20.5f * u, 6f * u, 20.5f * u);
                    p.lineTo(18f * u, 20.5f * u);
                    p.quadTo(19.5f * u, 20.5f * u, 19.5f * u, 19f * u);
                    p.lineTo(19.5f * u, 16f * u);
                    c.drawPath(p, paint);
                    break;
                case ICON_PLAY:
                    paint.setStyle(Paint.Style.FILL);
                    p.moveTo(8f * u, 5.5f * u); p.lineTo(19f * u, 12f * u);
                    p.lineTo(8f * u, 18.5f * u); p.close();
                    c.drawPath(p, paint);
                    break;
                case ICON_STOP:
                    paint.setStyle(Paint.Style.FILL);
                    c.drawRoundRect(new RectF(6.5f * u, 6.5f * u, 17.5f * u, 17.5f * u),
                            2.5f * u, 2.5f * u, paint);
                    break;
                case ICON_COPY:
                    rr(c, 8.5f, 8.5f, 20f, 20f, 2.5f, u);
                    p.moveTo(15.5f * u, 5.5f * u); p.lineTo(15.5f * u, 4.5f * u);
                    p.quadTo(15.5f * u, 4f * u, 15f * u, 4f * u);
                    p.lineTo(6.5f * u, 4f * u);
                    p.quadTo(4f * u, 4f * u, 4f * u, 6.5f * u);
                    p.lineTo(4f * u, 15f * u);
                    p.quadTo(4f * u, 15.5f * u, 4.5f * u, 15.5f * u);
                    p.lineTo(5.5f * u, 15.5f * u);
                    c.drawPath(p, paint);
                    break;
                case ICON_SHARE:
                    c.drawCircle(6f * u, 12f * u, 2.6f * u, paint);
                    c.drawCircle(17.5f * u, 5.5f * u, 2.6f * u, paint);
                    c.drawCircle(17.5f * u, 18.5f * u, 2.6f * u, paint);
                    line(c, 8.3f, 10.8f, 15.2f, 6.7f, u);
                    line(c, 8.3f, 13.2f, 15.2f, 17.3f, u);
                    break;
                case ICON_QR:
                    rr(c, 4f, 4f, 10f, 10f, 1.5f, u);
                    rr(c, 14f, 4f, 20f, 10f, 1.5f, u);
                    rr(c, 4f, 14f, 10f, 20f, 1.5f, u);
                    dot(c, 7f, 7f, u); dot(c, 17f, 7f, u); dot(c, 7f, 17f, u);
                    line(c, 14f, 14f, 20f, 14f, u);
                    line(c, 14f, 17.5f, 17f, 17.5f, u);
                    line(c, 20f, 17.5f, 20f, 20f, u);
                    line(c, 14f, 20f, 17f, 20f, u);
                    break;
                case ICON_CHECK:
                    p.moveTo(5f * u, 12.5f * u); p.lineTo(10f * u, 17.5f * u);
                    p.lineTo(19f * u, 7f * u);
                    c.drawPath(p, paint);
                    break;
                case ICON_SHIELD:
                    p.moveTo(12f * u, 3.5f * u);
                    p.lineTo(19f * u, 6f * u); p.lineTo(19f * u, 11.5f * u);
                    p.quadTo(19f * u, 17.5f * u, 12f * u, 20.5f * u);
                    p.quadTo(5f * u, 17.5f * u, 5f * u, 11.5f * u);
                    p.lineTo(5f * u, 6f * u); p.close();
                    c.drawPath(p, paint);
                    p.reset();
                    p.moveTo(9f * u, 11.8f * u); p.lineTo(11.2f * u, 14f * u);
                    p.lineTo(15.2f * u, 9.6f * u);
                    c.drawPath(p, paint);
                    break;
                case ICON_WIFI:
                    p.arcTo(new RectF(3f * u, 5f * u, 21f * u, 23f * u), 215, 110);
                    c.drawPath(p, paint); p.reset();
                    p.arcTo(new RectF(6.5f * u, 8.5f * u, 17.5f * u, 19.5f * u), 215, 110);
                    c.drawPath(p, paint); p.reset();
                    p.arcTo(new RectF(9.5f * u, 11.5f * u, 14.5f * u, 16.5f * u), 215, 110);
                    c.drawPath(p, paint);
                    dot(c, 12f, 18.8f, u);
                    break;
                case ICON_BOLT:
                    paint.setStyle(Paint.Style.FILL);
                    p.moveTo(13f * u, 2.8f * u); p.lineTo(5.5f * u, 13.5f * u);
                    p.lineTo(11f * u, 13.5f * u); p.lineTo(10f * u, 21.2f * u);
                    p.lineTo(18.5f * u, 10.2f * u); p.lineTo(12.8f * u, 10.2f * u);
                    p.close();
                    c.drawPath(p, paint);
                    break;
                case ICON_FOLDER:
                    p.moveTo(3.5f * u, 7f * u);
                    p.quadTo(3.5f * u, 5.5f * u, 5f * u, 5.5f * u);
                    p.lineTo(9.5f * u, 5.5f * u); p.lineTo(12f * u, 8.5f * u);
                    p.lineTo(19f * u, 8.5f * u);
                    p.quadTo(20.5f * u, 8.5f * u, 20.5f * u, 10f * u);
                    p.lineTo(20.5f * u, 17f * u);
                    p.quadTo(20.5f * u, 18.5f * u, 19f * u, 18.5f * u);
                    p.lineTo(5f * u, 18.5f * u);
                    p.quadTo(3.5f * u, 18.5f * u, 3.5f * u, 17f * u);
                    p.close();
                    c.drawPath(p, paint);
                    break;
                case ICON_REFRESH:
                    p.arcTo(new RectF(4.5f * u, 4.5f * u, 19.5f * u, 19.5f * u), -40, 290);
                    c.drawPath(p, paint);
                    p.reset();
                    p.moveTo(19.8f * u, 4.2f * u); p.lineTo(19.6f * u, 9.4f * u);
                    p.lineTo(14.6f * u, 8.6f * u);
                    c.drawPath(p, paint);
                    break;
                case ICON_PHONE_SERVER:
                    // Same glyph as the launcher icon: three stacked
                    // server slabs with an orbit arc (v2.5.7).
                    rr(c, 5.5f, 4.5f, 18.5f, 8.5f, 2f, u);
                    rr(c, 4.5f, 10f, 19.5f, 14f, 2f, u);
                    rr(c, 5.5f, 15.5f, 18.5f, 19.5f, 2f, u);
                    dot(c, 8f, 6.5f, u); dot(c, 7f, 12f, u);
                    dot(c, 8f, 17.5f, u);
                    p.arcTo(new RectF(1.5f * u, 8f * u, 22.5f * u, 16f * u),
                            160, 150);
                    c.drawPath(p, paint);
                    break;
                case ICON_BACK:
                    p.moveTo(15f * u, 4.5f * u); p.lineTo(7.5f * u, 12f * u);
                    p.lineTo(15f * u, 19.5f * u);
                    c.drawPath(p, paint);
                    break;
                case ICON_EXTERNAL:
                    p.moveTo(14f * u, 4.5f * u); p.lineTo(19.5f * u, 4.5f * u);
                    p.lineTo(19.5f * u, 10f * u);
                    c.drawPath(p, paint); p.reset();
                    line(c, 19.5f, 4.5f, 11f, 13f, u);
                    p.moveTo(19.5f * u, 14f * u); p.lineTo(19.5f * u, 18f * u);
                    p.quadTo(19.5f * u, 19.5f * u, 18f * u, 19.5f * u);
                    p.lineTo(6f * u, 19.5f * u);
                    p.quadTo(4.5f * u, 19.5f * u, 4.5f * u, 18f * u);
                    p.lineTo(4.5f * u, 6f * u);
                    p.quadTo(4.5f * u, 4.5f * u, 6f * u, 4.5f * u);
                    p.lineTo(10f * u, 4.5f * u);
                    c.drawPath(p, paint);
                    break;
                case ICON_BELL:
                    p.moveTo(6f * u, 16.5f * u);
                    p.lineTo(6f * u, 11f * u);
                    p.arcTo(new RectF(6f * u, 4f * u, 18f * u, 16f * u),
                            180, 180);
                    p.lineTo(18f * u, 16.5f * u);
                    p.lineTo(19.5f * u, 19f * u);
                    p.lineTo(4.5f * u, 19f * u);
                    p.close();
                    c.drawPath(p, paint);
                    p.reset();
                    p.arcTo(new RectF(10f * u, 19f * u, 14f * u, 22.5f * u),
                            20, 140);
                    c.drawPath(p, paint);
                    break;
                case ICON_SETTINGS:
                    c.drawCircle(12 * u, 12 * u, 3.4f * u, paint);
                    for (int i = 0; i < 8; i++) {
                        double ang = Math.PI / 4 * i;
                        float x1 = (float) (12 + 6.2 * Math.cos(ang));
                        float y1 = (float) (12 + 6.2 * Math.sin(ang));
                        float x2 = (float) (12 + 8.6 * Math.cos(ang));
                        float y2 = (float) (12 + 8.6 * Math.sin(ang));
                        line(c, x1, y1, x2, y2, u);
                    }
                    break;
                case ICON_ACTIVITY:
                    p.moveTo(3f * u, 12.5f * u);
                    p.lineTo(8f * u, 12.5f * u);
                    p.lineTo(10.5f * u, 5.5f * u);
                    p.lineTo(14f * u, 18.5f * u);
                    p.lineTo(16f * u, 12.5f * u);
                    p.lineTo(21f * u, 12.5f * u);
                    c.drawPath(p, paint);
                    break;
                case ICON_GRID:
                    rr(c, 4f, 4f, 10.5f, 10.5f, 2f, u);
                    rr(c, 13.5f, 4f, 20f, 10.5f, 2f, u);
                    rr(c, 4f, 13.5f, 10.5f, 20f, 2f, u);
                    rr(c, 13.5f, 13.5f, 20f, 20f, 2f, u);
                    break;
                case ICON_USER:
                    c.drawCircle(12 * u, 8.2f * u, 3.8f * u, paint);
                    p.arcTo(new RectF(4.5f * u, 13.5f * u, 19.5f * u,
                            23f * u), 200, 140);
                    c.drawPath(p, paint);
                    break;
                case ICON_SPARK:
                    p.moveTo(12f * u, 3.5f * u);
                    p.quadTo(13.2f * u, 9f * u, 18.5f * u, 10.5f * u);
                    p.quadTo(13.2f * u, 12f * u, 12f * u, 17.5f * u);
                    p.quadTo(10.8f * u, 12f * u, 5.5f * u, 10.5f * u);
                    p.quadTo(10.8f * u, 9f * u, 12f * u, 3.5f * u);
                    p.close();
                    c.drawPath(p, paint);
                    dot(c, 18.6f, 17.6f, u);
                    break;
                case ICON_CHEVRON:
                    p.moveTo(6f * u, 9.5f * u);
                    p.lineTo(12f * u, 15.5f * u);
                    p.lineTo(18f * u, 9.5f * u);
                    c.drawPath(p, paint);
                    break;
                default:
                    c.drawCircle(12 * u, 12 * u, 8 * u, paint);
                    break;
            }
        }

        private void rr(Canvas c, float l, float t, float r, float b,
                        float rad, float u) {
            c.drawRoundRect(new RectF(l * u, t * u, r * u, b * u),
                    rad * u, rad * u, paint);
        }

        private void line(Canvas c, float x1, float y1, float x2, float y2, float u) {
            c.drawLine(x1 * u, y1 * u, x2 * u, y2 * u, paint);
        }

        private void dot(Canvas c, float x, float y, float u) {
            Paint.Style old = paint.getStyle();
            paint.setStyle(Paint.Style.FILL);
            c.drawCircle(x * u, y * u, 1.15f * u, paint);
            paint.setStyle(old);
        }
    }

    /** Brand logo: the v4.2.1 launcher art (cloud + server +
        phone + WeChat/Alipay shield), rounded. Rendered from
        @mipmap/ic_launcher so the brand bar, the v4.2.7 lock
        page and the desktop icon always show the same new icon
        -- never the old hand-drawn cabinet glyph. */
    public static ImageView logoView(Activity a, int sizeDp) {
        ImageView iv = new ImageView(a);
        try {
            iv.setImageDrawable(a.getDrawable(R.mipmap.ic_launcher));
        } catch (Exception ignored) { }
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        final float corner = dp(a, Math.max(8, sizeDp / 5));
        iv.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override public void getOutline(View view,
                                             android.graphics.Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(),
                        view.getHeight(), corner);
            }
        });
        iv.setClipToOutline(true);
        iv.setBackground(glass(a, Math.max(8, sizeDp / 5)));
        iv.setLayoutParams(new LinearLayout.LayoutParams(
                dp(a, sizeDp), dp(a, sizeDp)));
        return iv;
    }

    /**
     * Holographic server core (v4.2.8): the launcher art (or the
     * site's own icon) on a glass plate, wrapped in three tilted
     * elliptical hologram orbits with glowing particles, light
     * trails and a soft breathing glow. Bound to the real server
     * state through HoloCore: STARTING wakes up (ripple, orbits
     * accelerate), RUNNING rotates continuously at three
     * different speeds/directions, STOPPING decelerates and
     * settles into a dim static outline, ERROR is a still
     * red-orange warning, never a fake running animation.
     * Frames run only while attached, visible and animating;
     * reduced-motion / animations-off snaps to a static frame.
     */
    public static final class ServerVisualView extends View {
        public static final int STATE_STOPPED = HoloCore.STOPPED;
        public static final int STATE_RUNNING = HoloCore.RUNNING;
        public static final int STATE_ERROR = HoloCore.ERROR;
        public static final int STATE_CONNECTING =
                HoloCore.CONNECTING;
        public static final int STATE_STARTING = HoloCore.STARTING;
        public static final int STATE_STOPPING = HoloCore.STOPPING;

        // Task-sheet palette: tech blue, glacier cyan, violet.
        private static final int BLUE = 0xFF168BFF;
        private static final int CYAN = 0xFF35D9FF;
        private static final int VIOLET = 0xFF8875FF;
        private static final int ERROR_ORANGE = 0xFFF97316;
        private static final int ERROR_RED = 0xFFEF4444;
        private static final int[] ORBIT_COLORS =
                {BLUE, CYAN, VIOLET};
        // Ellipse radii (x, y) as fractions of r, tilt degrees.
        private static final float[][] ORBITS = {
                {0.97f, 0.40f, -18f},
                {0.90f, 0.54f, 24f},
                {0.80f, 0.66f, -42f}};
        private static final int[] PARTICLES = {2, 1, 1};

        private final Activity activity;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final HoloCore.Engine engine = new HoloCore.Engine();
        private Bitmap art;
        private Bitmap siteIcon;
        private long lastFrameNs;
        private boolean frameQueued;

        public ServerVisualView(Activity a) {
            super(a);
            this.activity = a;
            setContentDescription("服务器状态图");
        }

        private boolean reducedMotion() {
            if (!animationsOn(activity)) return true;
            try {
                return ValueAnimator.getDurationScale() == 0f;
            } catch (Throwable ignored) {
                return false;
            }
        }

        public void setState(int newState) {
            engine.setState(newState, reducedMotion());
            invalidate();
            queueFrame();
        }
        /** v6.2: bind animation to real public probe latency. */
        public void setNetwork(boolean connected, long latencyMs) {
            engine.setNetwork(connected, latencyMs);
            invalidate(); queueFrame();
        }

        /**
         * v4.2.0: show the current site's own icon (favicon or
         * manually uploaded) in the glass plate, keeping the
         * orbits / glow / state dimming. Null restores the
         * default 手机服务器 launcher art -- never a blank plate.
         */
        public void setSiteIcon(Bitmap bmp, String description) {
            if (siteIcon == bmp) return;
            siteIcon = bmp;
            setContentDescription(description == null
                    || description.isEmpty()
                    ? "服务器状态图" : description);
            invalidate();
        }

        private Bitmap art() {
            if (art != null) return art;
            try {
                android.graphics.drawable.Drawable d =
                        activity.getDrawable(R.mipmap.ic_launcher);
                if (d == null) return null;
                art = Bitmap.createBitmap(384, 384,
                        Bitmap.Config.ARGB_8888);
                Canvas c = new Canvas(art);
                d.setBounds(0, 0, 384, 384);
                d.draw(c);
            } catch (Exception ignored) {
                art = null;
            }
            return art;
        }

        // ---- frame loop: only while visible and animating ----

        private void queueFrame() {
            if (frameQueued || reducedMotion()) return;
            if (!isAttachedToWindow()
                    || getVisibility() != View.VISIBLE
                    || !engine.animating()) return;
            frameQueued = true;
            postInvalidateOnAnimation();
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            lastFrameNs = 0;
            queueFrame();
        }

        @Override protected void onDetachedFromWindow() {
            frameQueued = false;
            lastFrameNs = 0;
            super.onDetachedFromWindow();
        }

        @Override protected void onWindowVisibilityChanged(
                int visibility) {
            super.onWindowVisibilityChanged(visibility);
            lastFrameNs = 0;
            if (visibility == View.VISIBLE) queueFrame();
        }

        @Override protected void onVisibilityChanged(
                View changedView, int visibility) {
            super.onVisibilityChanged(changedView, visibility);
            lastFrameNs = 0;
            if (visibility == View.VISIBLE) queueFrame();
        }

        private void advanceFrame() {
            long now = System.nanoTime();
            if (lastFrameNs != 0 && !reducedMotion()) {
                double dt = (now - lastFrameNs) / 1.0e9;
                // Battery saver: integrate in ~30fps steps.
                boolean saver = false;
                try {
                    android.os.PowerManager pm =
                            (android.os.PowerManager) activity
                                    .getSystemService(
                                            Context.POWER_SERVICE);
                    saver = pm != null && pm.isPowerSaveMode();
                } catch (Throwable ignored) { }
                if (!saver || dt >= 0.033) {
                    engine.step(dt);
                    lastFrameNs = now;
                }
            } else {
                lastFrameNs = now;
            }
        }

        // ---- drawing ----

        private static int withAlpha(int color, float alpha) {
            int a = Math.max(0, Math.min(255,
                    Math.round(alpha * 255f)));
            return Color.argb(a, Color.red(color),
                    Color.green(color), Color.blue(color));
        }

        private static int lerpColor(int a, int b, float t) {
            return Color.rgb(
                    Math.round(Color.red(a)
                            + (Color.red(b) - Color.red(a)) * t),
                    Math.round(Color.green(a)
                            + (Color.green(b) - Color.green(a)) * t),
                    Math.round(Color.blue(a)
                            + (Color.blue(b) - Color.blue(a)) * t));
        }

        /** Point on orbit i at parameter t, plus depth sin(t). */
        private float[] orbitPoint(int i, double t, float cx,
                                   float cy, float r) {
            double tilt = Math.toRadians(ORBITS[i][2]);
            double ex = Math.cos(t) * ORBITS[i][0] * r;
            double ey = Math.sin(t) * ORBITS[i][1] * r;
            double cos = Math.cos(tilt), sin = Math.sin(tilt);
            return new float[]{
                    (float) (cx + ex * cos - ey * sin),
                    (float) (cy + ex * sin + ey * cos)};
        }

        /**
         * One orbit as short segments so colour can gradient
         * around it, the far side can dim, and a light trail can
         * brighten behind each particle. front=false draws the
         * far half (behind the plate), front=true the near half.
         */
        private void drawOrbit(Canvas c, int i, boolean front,
                               float cx, float cy, float r,
                               float energy, boolean dark) {
            int state = engine.state();
            boolean error = state == STATE_ERROR;
            float baseAlpha = error ? 0.42f
                    : 0.10f + 0.55f * energy;
            if (!dark && !error) baseAlpha *= 0.85f;
            int segments = 72;
            float width = Math.max(1.4f, r * 0.015f)
                    * (i == 0 ? 1.15f : 0.9f);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            float[] prev = null;
            for (int s = 0; s <= segments; s++) {
                double t = s * Math.PI * 2.0 / segments;
                float[] p = orbitPoint(i, t, cx, cy, r);
                boolean isFront = Math.sin(t) > 0;
                if (prev != null && isFront == front) {
                    // Gradient blue -> cyan -> violet around ring.
                    float gt = (float) (s % segments)
                            / segments;
                    int col = error
                            ? lerpColor(ERROR_RED, ERROR_ORANGE, gt)
                            : gt < 0.5f
                                    ? lerpColor(ORBIT_COLORS[i],
                                            CYAN, gt * 2f)
                                    : lerpColor(CYAN,
                                            ORBIT_COLORS[(i + 2) % 3],
                                            (gt - 0.5f) * 2f);
                    if (state == STATE_STOPPED
                            || state == STATE_STOPPING) {
                        col = lerpColor(col, 0xFF7C8DA6,
                                1f - energy);
                    }
                    float depth = front ? 1f : 0.45f;
                    // Light trail: brighten just behind particles.
                    float trail = 0f;
                    for (int k = 0; k < PARTICLES[i]; k++) {
                        double pt = engine.angle(i)
                                + k * Math.PI * 2.0 / PARTICLES[i];
                        double behind = (pt - t)
                                * HoloCore.DIRECTIONS[i];
                        behind %= Math.PI * 2.0;
                        if (behind < 0) behind += Math.PI * 2.0;
                        if (behind < 1.1) {
                            trail = Math.max(trail,
                                    (float) (1.0 - behind / 1.1));
                        }
                    }
                    paint.setStrokeWidth(width
                            * (1f + trail * 0.9f * energy));
                    paint.setColor(withAlpha(col, Math.min(1f,
                            baseAlpha * depth
                                    + trail * 0.55f * energy)));
                    c.drawLine(prev[0], prev[1], p[0], p[1], paint);
                }
                prev = p;
            }
        }

        private void drawParticles(Canvas c, boolean front,
                                   float cx, float cy, float r,
                                   float energy) {
            int state = engine.state();
            if (energy <= 0.02f && state != STATE_ERROR) return;
            paint.setStyle(Paint.Style.FILL);
            for (int i = 0; i < ORBITS.length; i++) {
                for (int k = 0; k < PARTICLES[i]; k++) {
                    double t = engine.angle(i)
                            + k * Math.PI * 2.0 / PARTICLES[i];
                    if ((Math.sin(t) > 0) != front) continue;
                    float[] p = orbitPoint(i, t, cx, cy, r);
                    int col = state == STATE_ERROR
                            ? ERROR_ORANGE : ORBIT_COLORS[i];
                    float core = r * (i == 0 ? 0.040f : 0.032f);
                    float a = state == STATE_ERROR ? 0.75f
                            : Math.min(1f, 0.25f + energy);
                    // Soft halo, then bright core.
                    paint.setShader(new android.graphics
                            .RadialGradient(p[0], p[1], core * 3.2f,
                            withAlpha(col, a * 0.55f),
                            Color.TRANSPARENT,
                            android.graphics.Shader.TileMode.CLAMP));
                    c.drawCircle(p[0], p[1], core * 3.2f, paint);
                    paint.setShader(null);
                    paint.setColor(withAlpha(
                            lerpColor(col, Color.WHITE, 0.35f), a));
                    c.drawCircle(p[0], p[1], core, paint);
                }
            }
        }

        /** v6.2 high-res vector server core: layered glass slabs,
         * gradient, status lights. No bitmap stretch, no blur. */
        private void drawServerCore(Canvas c, float cx, float cy,
                float plate, float energy, boolean dark) {
            float w = plate * 0.62f, h = plate * 0.20f, gap = plate * 0.055f;
            float top = cy - (h * 3 + gap * 2) / 2f;
            for (int i = 0; i < 3; i++) {
                float y = top + i * (h + gap);
                RectF rct = new RectF(cx - w/2, y, cx + w/2, y + h);
                paint.setStyle(Paint.Style.FILL);
                paint.setShader(new android.graphics.LinearGradient(
                    rct.left, rct.top, rct.right, rct.bottom,
                    new int[]{withAlpha(BLUE, 0.55f+0.45f*energy),
                              withAlpha(VIOLET, 0.45f+0.45f*energy),
                              withAlpha(CYAN, 0.55f+0.45f*energy)},
                    null, android.graphics.Shader.TileMode.CLAMP));
                c.drawRoundRect(rct, h*0.32f, h*0.32f, paint);
                paint.setShader(null);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(Math.max(1f, plate*0.006f));
                paint.setColor(withAlpha(Color.WHITE, dark?0.35f:0.65f));
                c.drawRoundRect(rct, h*0.32f, h*0.32f, paint);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(withAlpha(Color.WHITE, 0.85f));
                c.drawCircle(rct.left + w*0.14f, y + h/2, h*0.13f, paint);
                paint.setColor(withAlpha(CYAN, 0.35f+0.65f*energy));
                c.drawCircle(rct.left + w*0.28f, y + h/2, h*0.10f, paint);
                paint.setColor(withAlpha(Color.WHITE, 0.55f));
                RectF slot = new RectF(cx + w*0.05f, y + h*0.38f,
                        rct.right - w*0.10f, y + h*0.62f);
                c.drawRoundRect(slot, h*0.12f, h*0.12f, paint);
            }
        }
        @Override protected void onDraw(Canvas c) {
            frameQueued = false;
            advanceFrame();
            float w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            float cx = w / 2f, cy = h / 2f;
            float r = Math.min(w, h) / 2f;
            boolean dark = isDark(activity);
            int state = engine.state();
            float energy = (float) (engine.energy()
                    * (0.35 + 0.65 * Math.min(1.0, engine.netFactor())));
            float breath = (float) engine.breath() * energy;
            int glow = state == STATE_ERROR ? ERROR_ORANGE
                    : state == STATE_CONNECTING
                            ? warning(activity) : BLUE;
            // Soft glow behind the plate, breathing with energy.
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(new android.graphics.RadialGradient(
                    cx, cy, r, withAlpha(glow,
                            (state == STATE_ERROR ? 0.16f
                                    : 0.05f + 0.24f * energy)
                                    * (1f + breath * 0.18f)),
                    Color.TRANSPARENT,
                    android.graphics.Shader.TileMode.CLAMP));
            c.drawCircle(cx, cy, r, paint);
            paint.setShader(null);
            // Wake-up ripple expanding from the core.
            float ripple = (float) engine.ripple();
            if (ripple < 1f) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(Math.max(1.5f,
                        r * 0.02f * (1f - ripple)));
                paint.setColor(withAlpha(CYAN,
                        (1f - ripple) * 0.65f));
                c.drawCircle(cx, cy,
                        r * (0.34f + 0.62f * ripple), paint);
            }
            // Radar sweep while public network is up.
            if (engine.netConnected() && energy > 0.05f
                    && state != STATE_ERROR) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(Math.max(1f, r * 0.008f));
                for (int k = 1; k <= 2; k++) {
                    float rr = r * (0.55f + 0.22f * k)
                            * (0.7f + 0.3f * (float) engine.radar());
                    paint.setColor(withAlpha(CYAN,
                            0.10f * energy / k));
                    c.drawCircle(cx, cy, rr, paint);
                }
            }
            // Far halves of the orbits pass behind the plate.
            for (int i = 0; i < ORBITS.length; i++) {
                drawOrbit(c, i, false, cx, cy, r, energy, dark);
            }
            drawParticles(c, false, cx, cy, r, energy);
            // Glass plate + icon, gently breathing in scale.
            float plate = r * 1.18f
                    * (1f + breath * 0.012f);
            RectF plateRect = new RectF(cx - plate / 2f,
                    cy - plate / 2f, cx + plate / 2f,
                    cy + plate / 2f);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(dark ? Color.argb(120, 30, 42, 61)
                    : Color.argb(170, 255, 255, 255));
            float corner = plate * 0.24f;
            c.drawRoundRect(plateRect, corner, corner, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(1f, r * 0.012f));
            paint.setColor(stroke(activity));
            c.drawRoundRect(plateRect, corner, corner, paint);
            // v4.2.0: site icon replaces the launcher art inside
            // the same glass plate; contain-fit, never stretched.
            Bitmap bmp = siteIcon;
            if (bmp == null) drawServerCore(c, cx, cy, plate, energy, dark);
            if (bmp != null) {
                float inset = plate * (siteIcon != null
                        ? 0.13f : 0.07f);
                RectF box = new RectF(plateRect.left + inset,
                        plateRect.top + inset,
                        plateRect.right - inset,
                        plateRect.bottom - inset);
                RectF dst = box;
                if (siteIcon != null && bmp.getWidth() > 0
                        && bmp.getHeight() > 0) {
                    float scale = Math.min(
                            box.width() / bmp.getWidth(),
                            box.height() / bmp.getHeight());
                    float dw = bmp.getWidth() * scale;
                    float dh = bmp.getHeight() * scale;
                    dst = new RectF(cx - dw / 2f, cy - dh / 2f,
                            cx + dw / 2f, cy + dh / 2f);
                }
                paint.setStyle(Paint.Style.FILL);
                float dim = 1f - energy;
                if (dim > 0.02f) {
                    // Dim + desaturate as energy leaves.
                    android.graphics.ColorMatrix cm =
                            new android.graphics.ColorMatrix();
                    cm.setSaturation(0.25f + 0.75f * energy);
                    paint.setColorFilter(new android.graphics
                            .ColorMatrixColorFilter(cm));
                    paint.setAlpha(Math.round(
                            255f - 105f * dim));
                }
                c.save();
                Path clip = new Path();
                float clipCorner = siteIcon != null
                        ? Math.min(corner * 0.85f,
                                Math.min(dst.width(), dst.height())
                                        * 0.22f)
                        : corner * 0.85f;
                clip.addRoundRect(dst, clipCorner, clipCorner,
                        Path.Direction.CW);
                c.clipPath(clip);
                c.drawBitmap(bmp, null, dst, paint);
                c.restore();
                paint.setColorFilter(null);
                paint.setAlpha(255);
                // Breathing brightness sheen over the icon.
                if (energy > 0.02f) {
                    paint.setColor(withAlpha(Color.WHITE,
                            0.05f * energy
                                    * (0.5f + breath * 0.5f)));
                    c.drawRoundRect(dst, clipCorner, clipCorner,
                            paint);
                }
            }
            if (state == STATE_ERROR) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(Math.max(2f, r * 0.03f));
                paint.setColor(ERROR_ORANGE);
                c.drawRoundRect(plateRect, corner, corner, paint);
            }
            // Near halves of the orbits pass in front.
            for (int i = 0; i < ORBITS.length; i++) {
                drawOrbit(c, i, true, cx, cy, r, energy, dark);
            }
            drawParticles(c, true, cx, cy, r, energy);
            queueFrame();
        }
    }

    /** Static status dot: semantic color stays small. */
    public static final class PulseDot extends View {
        private int color = Color.GRAY;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        public PulseDot(Activity a) {
            super(a);
            int s = dp(a, 18);
            setLayoutParams(new LinearLayout.LayoutParams(s, s));
        }

        public void setState(int color, boolean active) {
            if (this.color == color) return;
            this.color = color;
            invalidate();
        }

        @Override protected void onDraw(Canvas c) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f;
            paint.setColor(color);
            c.drawCircle(cx, cy, dp((Activity) getContext(), 4), paint);
        }
    }

    /** Empty-state block: quiet neutral medallion + title + text. */
    public static LinearLayout emptyState(Activity a, int iconType,
                                          String title, String desc) {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(dp(a, 16), dp(a, 12), dp(a, 16), dp(a, 8));
        LinearLayout medallion = new LinearLayout(a);
        medallion.setGravity(Gravity.CENTER);
        medallion.setBackground(glass(a, 999));
        medallion.setElevation(0);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                dp(a, 40), dp(a, 40));
        medallion.setLayoutParams(mlp);
        medallion.addView(icon(a, iconType, 20, textMuted(a)));
        box.addView(medallion);
        TextView t = label(a, title, 15, true, textPrimary(a));
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(a, 8), 0, 0);
        box.addView(t);
        TextView d = hint(a, desc);
        d.setGravity(Gravity.CENTER);
        box.addView(d);
        return box;
    }

    public static void toast(Activity a, String msg) {
        // Async callbacks often toast after the user backed out;
        // a dead Activity token can BadToken-crash on some OEMs.
        try {
            if (a == null) return;
            android.content.Context ctx =
                    (a.isFinishing() || a.isDestroyed())
                            ? a.getApplicationContext() : a;
            Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show();
        } catch (Throwable ignored) { }
    }

    /**
     * Copy to the clipboard, never crash. Some OEM builds throw
     * SecurityException / IllegalStateException from setPrimaryClip
     * (background clipboard restrictions, clipboard service down);
     * a copy button must degrade to a Chinese hint, not a crash.
     * Returns true only when the text really landed.
     */
    public static boolean copyText(Context ctx, String label, String text) {
        try {
            if (ctx == null || text == null) return false;
            ClipboardManager cm = (ClipboardManager)
                    ctx.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null) return false;
            cm.setPrimaryClip(ClipData.newPlainText(
                    label == null ? "手机服务器" : label, text));
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    /** QR bitmap only — safe to call on a background thread so the
        encode + scale never runs on the UI thread during refresh. */
    public static Bitmap qrBitmap(Activity a, String text, int sizeDp) {
        try {
            boolean[][] modules = QrCore.encode(text, 64);
            int n = modules.length;
            Bitmap bmp = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
            for (int y = 0; y < n; y++) {
                for (int x = 0; x < n; x++) {
                    bmp.setPixel(x, y, modules[y][x]
                            ? Color.BLACK : Color.WHITE);
                }
            }
            return Bitmap.createScaledBitmap(
                    bmp, dp(a, sizeDp), dp(a, sizeDp), false);
        } catch (Exception e) {
            return null;
        }
    }

    /** QR code in a clean white rounded frame (bitmap pre-made). */
    public static ImageView qrImageView(Activity a, Bitmap bmp, int sizeDp) {
        if (bmp == null) return null;
        ImageView iv = new ImageView(a);
        iv.setImageBitmap(bmp);
        GradientDrawable frame = new GradientDrawable();
        frame.setColor(Color.WHITE);
        frame.setCornerRadius(dp(a, 12));
        iv.setBackground(frame);
        iv.setClipToOutline(true);
        iv.setPadding(dp(a, 10), dp(a, 10), dp(a, 10), dp(a, 10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                dp(a, sizeDp), dp(a, sizeDp));
        lp.topMargin = dp(a, 12);
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        iv.setLayoutParams(lp);
        return iv;
    }

    public static ImageView qrImage(Activity a, String text, int sizeDp) {
        return qrImageView(a, qrBitmap(a, text, sizeDp), sizeDp);
    }
}
