package com.yamada.embypocket;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import java.io.File;

/**
 * Wallpaper legibility scrim.
 *
 * <p>The shell draws {@code wallpaper} and then a translucent page on top, so the
 * wallpaper shows through every surface. Text colour comes from the theme and was
 * authored against {@code theme.bg}, never against the wallpaper — swap in a bright
 * image and near-white text lands on near-white pixels. Contrast tanks and nobody
 * notices, because nothing in the pipeline ever looks at the image.
 *
 * <p>This class reads the actual wallpaper luminance and derives one extra scrim
 * layer that sits between the wallpaper and the page. Its colour follows the theme's
 * text polarity (dark scrim for light text, light scrim for dark text) and its
 * opacity is solved by bisection so the composited background clears WCAG AA
 * (4.5:1) against {@code theme.text}. Bisection instead of closed-form algebra:
 * the composite is monotone in alpha in both directions, so 20 halvings are exact
 * enough and cannot disagree with the monotonicity contract.
 *
 * <p>No wallpaper, or an unreadable one, yields a fully transparent scrim, so every
 * existing theme keeps the exact look it had before this class existed.
 */
final class WallContrast {

    /** WCAG AA for normal body text. */
    static final float TARGET = 4.5f;
    /** Solve slightly past the target so rounding never lands under it. */
    private static final float SOLVE_TARGET = 4.62f;

    /** Alpha returned when there is no wallpaper: leave the authored look alone. */
    private static final float NONE = 0f;

    /** How far to sample around the centre of the image, as a fraction of its size. */
    private static final float SAMPLE_SPAN = 0.5f;

    private WallContrast() {}

    // ---- colour maths ------------------------------------------------------

    /** WCAG relative luminance of an sRGB colour, 0 (black) .. 1 (white). */
    static double luminance(int color) {
        return 0.2126 * channel(((color >> 16) & 0xFF))
             + 0.7152 * channel(((color >> 8) & 0xFF))
             + 0.0722 * channel((color & 0xFF));
    }

    private static double channel(int v) {
        double c = v / 255.0;
        return c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }

    /** WCAG contrast ratio between two luminances, 1 .. 21. */
    static double ratio(double l1, double l2) {
        double hi = Math.max(l1, l2), lo = Math.min(l1, l2);
        return (hi + 0.05) / (lo + 0.05);
    }

    /** Source-over composite of {@code scrim} at {@code alpha} onto {@code base}. */
    static int over(int base, int scrim, float alpha) {
        float a = clamp01(alpha);
        int r = Math.round(((base >> 16) & 0xFF)   * (1f - a) + ((scrim >> 16) & 0xFF)   * a);
        int g = Math.round(((base >> 8) & 0xFF) * (1f - a) + ((scrim >> 8) & 0xFF) * a);
        int b = Math.round((base & 0xFF)  * (1f - a) + (scrim & 0xFF)  * a);
        return (0xFF000000 | (r << 16) | (g << 8) | b);
    }

    private static float clamp01(float v) {
        if (Float.isNaN(v) || Float.isInfinite(v)) return 0f;
        return v < 0f ? 0f : (v > 1f ? 1f : v);
    }

    /**
     * Opacity of a scrim of colour {@code scrim} over {@code base} needed to reach
     * {@link #SOLVE_TARGET} against {@code textLuma}. Returns 0 when the pair already
     * clears it, so a legible combination is never dimmed "just in case".
     */
    static float solve(double baseLuma, double textLuma, int scrim) {
        if (ratio(baseLuma, textLuma) >= SOLVE_TARGET) return NONE;

        // Composite straight in sRGB double space. Routing through an 8-bit grey
        // (pack -> over -> luminance) round-trips the value and lands a few percent
        // under the target, which is exactly the "still slightly muddy" complaint
        // this whole class exists to prevent.
        double baseR = ungamma(baseLuma), baseG = baseR, baseB = baseR;
        double sR = ungammaOf((scrim >> 16) & 0xFF);
        double sG = ungammaOf((scrim >> 8) & 0xFF);
        double sB = ungammaOf(scrim & 0xFF);

        float lo = 0f, hi = 1f;
        for (int i = 0; i < 30; i++) {
            float mid = (lo + hi) / 2f;
            double m = mid;
            double l = 0.2126 * gamma(baseR * (1 - m) + sR * m)
                     + 0.7152 * gamma(baseG * (1 - m) + sG * m)
                     + 0.0722 * gamma(baseB * (1 - m) + sB * m);
            if (ratio(l, textLuma) >= SOLVE_TARGET) hi = mid;
            else lo = mid;
        }
        return Math.min(hi, MAX_ALPHA);
    }

    /** Darkest scrim we will paint; past this the wallpaper stops being a wallpaper. */
    static final float MAX_ALPHA = 0.82f;

    /**
     * A neutral grey whose luminance is {@code luma}, used to re-enter
     * {@link #over} when only a luminance figure is available.
     */
    private static int pack(double luma) {
        int v = (int) Math.round(Math.max(0.0, Math.min(1.0, luma)) * 255);
        return (0xFF000000 | (v << 16) | (v << 8) | v);
    }

    /** Inverse of {@link #channel}: linear light back to 0..1 sRGB. */
    private static double ungammaOf(int v) {
        double c = v / 255.0;
        return c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }

    /** Linear luminance of a neutral grey back to an sRGB 0..1 component. */
    private static double ungamma(double luma) {
        double c = Math.max(0.0, Math.min(1.0, luma));
        return c <= 0.0031308 ? c * 12.92 : 1.055 * Math.pow(c, 1 / 2.4) - 0.055;
    }

    /** 0..1 sRGB component to linear light. */
    private static double gamma(double c) {
        return c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }

    // ---- theme / wallpaper wiring ------------------------------------------

    /** Scrim colour for the current theme: dark behind light text, light behind dark text. */
    static int scrimColor() {
        Theme t = Theme.get();
        double textLuma = luminance(t.text);
        return textLuma >= 0.5 ? 0xFF000000 : 0xFFFFFFFF;
    }

    /**
     * ARGB for the scrim layer between wallpaper and page. Transparent when there is
     * no wallpaper or the combination is already legible.
     */
    static int scrim() {
        Theme t = Theme.get();
        if (t.wallpaper == null || t.wallpaper.trim().isEmpty()) return 0;
        Double luma = cachedLuminance(t.wallpaper);
        if (luma == null) return 0;
        double textLuma = luminance(t.text);
        int colour = textLuma >= 0.5 ? 0xFF000000 : 0xFFFFFFFF;
        float alpha = solve(luma, textLuma, colour);
        if (alpha <= 0f) return 0;
        return Ui.alpha(colour, alpha);
    }

    private static String cachedPath;
    private static long cachedStamp;
    private static Double cachedLuma;

    /** Decoding a 4K wallpaper on every theme refresh is not worth it; key on path + mtime. */
    private static Double cachedLuminance(String path) {
        long stamp;
        try { stamp = new File(path).lastModified(); } catch (Throwable t) { stamp = 0L; }
        if (path.equals(cachedPath) && stamp == cachedStamp) return cachedLuma;
        Double luma = wallpaperLuminance(path);
        cachedPath = path; cachedStamp = stamp; cachedLuma = luma;
        return luma;
    }

    /**
     * Mean luminance of the wallpaper's central area, or {@code null} when there is
     * no file, it cannot be decoded, or it is degenerate. Sampled downscaled so a
     * 4K wallpaper costs nothing.
     */
    static Double wallpaperLuminance(String path) {
        if (path == null || path.trim().isEmpty()) return null;

        BitmapFactory.Options probe = new BitmapFactory.Options();
        probe.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(path, probe);
        if (probe.outWidth <= 0 || probe.outHeight <= 0) return null;

        BitmapFactory.Options opts = new BitmapFactory.Options();
        int longest = Math.max(probe.outWidth, probe.outHeight);
        opts.inSampleSize = Math.max(1, longest / 96);
        Bitmap bmp;
        try {
            bmp = BitmapFactory.decodeFile(path, opts);
        } catch (OutOfMemoryError | RuntimeException e) {
            return null;
        }
        if (bmp == null) return null;

        try {
            int x0 = Math.max(0, (int) (bmp.getWidth()  * (0.5f - SAMPLE_SPAN / 2f)));
            int y0 = Math.max(0, (int) (bmp.getHeight() * (0.5f - SAMPLE_SPAN / 2f)));
            int w = Math.max(1, Math.min(bmp.getWidth()  - x0, (int) (bmp.getWidth()  * SAMPLE_SPAN)));
            int h = Math.max(1, Math.min(bmp.getHeight() - y0, (int) (bmp.getHeight() * SAMPLE_SPAN)));

            int[] row = new int[w];
            double sum = 0;
            int n = 0;
            for (int y = y0; y < y0 + h; y++) {
                bmp.getPixels(row, 0, w, x0, y, w, 1);
                for (int i = 0; i < w; i++) {
                    int p = row[i];
                    if (((p >>> 24) & 0xFF) < 8) continue;   // fully transparent padding
                    sum += luminance(p);
                    n++;
                }
            }
            return n == 0 ? null : sum / n;
        } finally {
            bmp.recycle();
        }
    }
}
