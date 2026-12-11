package com.yamada.embypocket;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.util.TypedValue;
import android.view.View;

/** Density helpers and the small drawing primitives the native UI needs. */
final class Ui {

    // Deliberately non-final: Theme.apply() rewrites these in place, and every
    // call site reads them fresh at draw time. A final field would be inlined by
    // javac and the theme switch would silently do nothing.
    static int BG        = 0xFF0B0D10;
    static int BG_ELEV   = 0xFF14171C;
    static int CARD      = 0xFF1A1E24;
    static int TEXT      = 0xFFF2F4F7;
    static int TEXT_DIM  = 0xFF9BA3AE;
    static int TEXT_MUTE = 0xFF6B737E;
    static int ACCENT    = 0xFFE8B04B;
    static int LINE      = 0x1AFFFFFF;

    /**
     * Page background. With a wallpaper set the page must let it through, so it
     * becomes a light veil; without one it is the solid theme background.
     */
    static int veil() {
        Theme t = Theme.get();
        if (t != null && t.wallpaper != null && !t.wallpaper.isEmpty()) {
            return alpha(t.bg, t.style == null ? 0.40f : t.style.wallVeil);
        }
        return t != null ? t.bg : BG;
    }

    private Ui() {}

    static int errorText(Context c) {
        return UiStyle.isLumenDay(c) ? 0xFF982338 : 0xFFFFADB5;
    }

    static int successText(Context c) {
        return UiStyle.isLumenDay(c) ? 0xFF17613A : 0xFF73DC97;
    }

    static GradientDrawable inputSurface(Context c) {
        return roundStroke(alpha(TEXT, .06f), dp(c, 9), dp(c, 1), alpha(TEXT, .28f));
    }

    static int alertTheme(Context c) {
        return UiStyle.isLumenDay(c) ? R.style.BpDialogDay
                : R.style.BpDialogNight;
    }

    static int systemBarIconFlags(Context c) {
        if (!UiStyle.isLumenDay(c)) return 0;
        int flags = android.os.Build.VERSION.SDK_INT >= 23 ? View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR : 0;
        if (android.os.Build.VERSION.SDK_INT >= 26) flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        return flags;
    }

    static int dp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                c.getResources().getDisplayMetrics()));
    }

    static int gap(Context c, float value) {
        StyleTokens style = Theme.get().style;
        return dp(c, value * Math.max(0.75f, Math.min(1.5f, style.spacingScale)));
    }

    static int pagePad(Context c) { return dp(c, Theme.get().style.pagePadding); }

    static int sp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v,
                c.getResources().getDisplayMetrics()));
    }

    static GradientDrawable round(int color, float radiusPx) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radiusPx);
        return d;
    }

    /** D-pad focus must be visible on a TV: solid pill plus an accent ring while focused. */
    static StateListDrawable focusRing(int color, int accent, float radiusPx, int strokePx) {
        StateListDrawable states = new StateListDrawable();
        GradientDrawable on = round(color, radiusPx);
        on.setStroke(strokePx, accent);
        states.addState(new int[]{android.R.attr.state_focused}, on);
        GradientDrawable pressed = round(alpha(color, .86f), radiusPx);
        states.addState(new int[]{android.R.attr.state_pressed}, pressed);
        states.addState(new int[]{}, round(color, radiusPx));
        return states;
    }

    static GradientDrawable roundStroke(int color, float radiusPx, int strokePx, int strokeColor) {
        GradientDrawable d = round(color, radiusPx);
        d.setStroke(strokePx, strokeColor);
        return d;
    }

    /** Bottom-up themed scrim; title colour remains editable on both light and dark themes. */
    static GradientDrawable scrim() {
        int color = Theme.get().bg;
        return new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{ alpha(color,0.95f), alpha(color,0.86f), alpha(color,0.40f), alpha(color,0f) });
    }

    /**
     * Hero scrim: soft in the middle where the title sits, zero at both edges so
     * the artwork can melt into a wallpaper instead of ending on a dark shelf.
     */
    static GradientDrawable heroScrim(float strength) {
        float s = Float.isNaN(strength) ? 0.55f : Math.max(0f, Math.min(1f, strength));
        int color = Theme.get().bg;
        return new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{ alpha(color,0f), alpha(color,0.42f*s), alpha(color,0.88f*s),
                           alpha(color,1.00f*s), alpha(color,0.72f*s), alpha(color,0.34f*s), alpha(color,0f) });
    }

    /** Contents sheet background: transparent so the wallpaper shows, unless the theme pins it. */
    static int contentSurface() {
        Theme t = Theme.get();
        if (t == null) return BG;
        if (t.style != null && t.style.clearSurface) return Color.TRANSPARENT;
        return alpha(t.bg, t.style == null ? 0.92f : t.style.homeSurfaceOpacity);
    }

    private static int STATUS_BAR = -1;

    /** Height of the system status bar, so the home hero can run behind it. */
    static int statusBar(Context c) {
        if (STATUS_BAR > 0) return STATUS_BAR;
        int height = 0;
        try {
            int id = c.getResources().getIdentifier("status_bar_height", "dimen", "android");
            if (id > 0) height = c.getResources().getDimensionPixelSize(id);
        } catch (Exception ignored) {}
        if (height <= 0) height = dp(c, 24f);
        STATUS_BAR = height;
        return height;
    }

    static boolean hasWallpaper() {
        Theme t = Theme.get();
        return t != null && t.wallpaper != null && !t.wallpaper.isEmpty();
    }

    /** Page background: with a wallpaper and the clear-surface switch on, paint nothing at all. */
    static int pageSurface() {
        Theme t = Theme.get();
        if (t == null) return BG;
        if (t.style != null && t.style.clearSurface && hasWallpaper()) return Color.TRANSPARENT;
        return veil();
    }

    static GradientDrawable scrimSide() {
        int color = Theme.get().bg;
        return new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{ alpha(color,0.90f), alpha(color,0.60f), alpha(color,0f) });
    }

    static void pad(View v, Context c, float l, float t, float r, float b) {
        v.setPadding(dp(c, l), dp(c, t), dp(c, r), dp(c, b));
    }

    static int alpha(int color, float a) {
        if (Float.isNaN(a) || Float.isInfinite(a)) a = 0f;
        return Color.argb(Math.round(255 * Math.max(0f, Math.min(1f, a))), Color.red(color), Color.green(color), Color.blue(color));
    }

    /**
     * 遥控器焦点：让卡片能被方向键选中，选中时轻轻放大。
     * 触摸屏上不装，否则手指点完焦点框会一直留着。
     */
    static void tvFocus(View v, boolean tv) {
        if (!tv || v == null) return;
        v.setFocusable(true);
        v.setFocusableInTouchMode(false);
        v.setClickable(true);
        v.setOnFocusChangeListener((view, has) -> {
            view.animate().cancel();
            float s = has ? 1.05f : 1f;
            view.animate().scaleX(s).scaleY(s).setDuration(has ? 150 : 120).start();
            view.setSelected(has);
        });
    }
}
