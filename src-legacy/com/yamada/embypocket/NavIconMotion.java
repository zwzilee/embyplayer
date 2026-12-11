package com.yamada.embypocket;

import android.animation.ValueAnimator;
import android.os.Build;
import android.view.View;
import android.view.animation.OvershootInterpolator;

/** One-shot icon responses; no animation is posted when the chrome is idle. */
final class NavIconMotion {
    private static final OvershootInterpolator SETTLE = new OvershootInterpolator(1.3f);

    static boolean enabled(StyleTokens style) {
        return style.animations && (Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled());
    }

    static long duration(float milliseconds, StyleTokens style) {
        float speed = style.animationSpeed;
        if (Float.isNaN(speed) || Float.isInfinite(speed)) speed = 1f;
        return Math.round(milliseconds / Math.max(.5f, Math.min(2f, speed)));
    }

    static void stop(View icon) {
        if (icon == null) return;
        icon.animate().cancel();
        icon.setScaleX(1f); icon.setScaleY(1f);
        icon.setRotation(0f); icon.setTranslationY(0f);
    }

    static void pressSearch(View icon, StyleTokens style) {
        stop(icon);
        if (!enabled(style)) return;
        icon.animate().scaleX(.83f).scaleY(.83f).rotation(-13f)
                .setInterpolator(new android.view.animation.DecelerateInterpolator())
                .setDuration(duration(85f, style)).start();
    }

    static void releaseSearch(View icon, StyleTokens style) {
        icon.animate().cancel();
        if (!enabled(style)) { stop(icon); return; }
        icon.animate().scaleX(1f).scaleY(1f).rotation(0f).setInterpolator(SETTLE)
                .setDuration(duration(145f, style)).start();
    }

    static void respond(View icon, int kind, int direction, StyleTokens style) {
        stop(icon);
        if (!enabled(style) || !icon.isShown() || !icon.isAttachedToWindow()) return;
        float rotation = 0f, lift = 1f, scale = .87f;
        switch (kind) {
            case LucideNavGlyph.HOME: rotation = 12f * direction; lift = 1.5f; break;
            case LucideNavGlyph.WATCH: lift = .5f; scale = .78f; break;
            case LucideNavGlyph.SERVERS: lift = 3f; break;
            case LucideNavGlyph.SETTINGS: rotation = -32f; lift = 0f; break;
        }
        icon.setScaleX(scale); icon.setScaleY(scale);
        icon.setRotation(rotation);
        icon.setTranslationY(Ui.dp(icon.getContext(), lift));
        icon.animate().scaleX(1f).scaleY(1f).rotation(0f).translationY(0f)
                .setInterpolator(SETTLE).setDuration(duration(225f, style)).start();
    }
}
