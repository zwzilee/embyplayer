package com.yamada.embypocket;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Movie;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.widget.SeekBar;

import java.io.InputStream;
import java.util.Random;

/**
 * Progress-bar skins for the player.
 *
 * "classic" is the thin white bar the app has always used. "grass" is a wider, shorter
 * meadow band with a running Shin-chan sticker as the thumb - the bar reads like ground the
 * character runs along.
 */
final class SeekSkin {
    static final String CLASSIC = "classic";
    static final String GRASS = "grass";
    static final String RAINBOW = "rainbow";

    private SeekSkin() {}

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("player_prefs", Context.MODE_PRIVATE);
    }

    static String current(Context c) {
        String v = prefs(c).getString("seek_style", CLASSIC);
        if (GRASS.equals(v) || RAINBOW.equals(v)) return v;
        return CLASSIC;
    }

    static void set(Context c, String style) {
        String v = (GRASS.equals(style) || RAINBOW.equals(style)) ? style : CLASSIC;
        prefs(c).edit().putString("seek_style", v).apply();
    }

    /** True for the styles drawn with the running sticker instead of a plain thumb. */
    static boolean hasSticker(String style) {
        return GRASS.equals(style) || RAINBOW.equals(style);
    }

    /** Which bundled GIF rides on the bar: a different character per style. */
    static String thumbAsset(String style) {
        return RAINBOW.equals(style) ? "server-icons-local/1000024167.gif" : "shin-running.gif";
    }

    static String label(Context c) {
        String v = current(c);
        if (RAINBOW.equals(v)) return "彩虹猫";
        if (GRASS.equals(v)) return "草地小新";
        return "经典细条";
    }

    /* ------------------------------------------------------------------ apply */

    /** Rewrites the seek bar's drawables; safe to call again when the style changes. */
    static void apply(Context ctx, SeekBar seek, String style) {
        if (seek == null) return;
        if (RAINBOW.equals(style)) {
            int thickness = Ui.dp(ctx, 10);
            int radius = Ui.dp(ctx, 5);
            Drawable trackDrawable = Ui.round(0xFF4A4F5B, radius); // neutral, unplayed
            Drawable playedDrawable = new RainbowDrawable(radius);
            Drawable bufferedDrawable = Ui.round(0x66FFFFFF, radius);

            android.graphics.drawable.ClipDrawable clipPlayed =
                    new android.graphics.drawable.ClipDrawable(playedDrawable,
                            android.view.Gravity.START,
                            android.graphics.drawable.ClipDrawable.HORIZONTAL);
            android.graphics.drawable.ClipDrawable clipBuffered =
                    new android.graphics.drawable.ClipDrawable(bufferedDrawable,
                            android.view.Gravity.START,
                            android.graphics.drawable.ClipDrawable.HORIZONTAL);
            android.graphics.drawable.LayerDrawable layers = new android.graphics.drawable.LayerDrawable(
                    new Drawable[]{trackDrawable, clipBuffered, clipPlayed});
            layers.setId(0, android.R.id.background);
            layers.setId(1, android.R.id.secondaryProgress);
            layers.setId(2, android.R.id.progress);
            for (int i = 0; i < 3; i++) {
                layers.setLayerHeight(i, thickness);
                layers.setLayerGravity(i, android.view.Gravity.CENTER_VERTICAL);
            }
            seek.setProgressDrawable(layers);
            seek.setThumb(null);
            seek.setThumbOffset(0);
            seek.setProgressTintList(null);
            seek.setProgressBackgroundTintList(null);
            seek.setThumbTintList(null);
            seek.setSplitTrack(false);
            seek.setPadding(Ui.dp(ctx, 10), 0, Ui.dp(ctx, 10), 0);
            seek.setMinimumHeight(0);
            seek.requestLayout();
            seek.invalidate();
            return;
        }
        if (GRASS.equals(style)) {
            int thickness = Ui.dp(ctx, 10);
            int radius = Ui.dp(ctx, 5);
            Drawable base = new GrassDrawable(radius, false);
            Drawable played = new GrassDrawable(radius, true);
            Drawable buffered = new GrassDrawable(radius, false);
            ((GrassDrawable) buffered).tint(0x66FFFFFF);

            android.graphics.drawable.ClipDrawable clipPlayed =
                    new android.graphics.drawable.ClipDrawable(played,
                            android.view.Gravity.START,
                            android.graphics.drawable.ClipDrawable.HORIZONTAL);
            android.graphics.drawable.ClipDrawable clipBuffered =
                    new android.graphics.drawable.ClipDrawable(buffered,
                            android.view.Gravity.START,
                            android.graphics.drawable.ClipDrawable.HORIZONTAL);
            android.graphics.drawable.LayerDrawable layers = new android.graphics.drawable.LayerDrawable(
                    new Drawable[]{base, clipBuffered, clipPlayed});
            layers.setId(0, android.R.id.background);
            layers.setId(1, android.R.id.secondaryProgress);
            layers.setId(2, android.R.id.progress);
            for (int i = 0; i < 3; i++) {
                layers.setLayerHeight(i, thickness);
                layers.setLayerGravity(i, android.view.Gravity.CENTER_VERTICAL);
            }
            seek.setProgressDrawable(layers);
            // A SeekBar thumb is clipped to the control's own bounds, which cut the sticker in
            // half. The player draws it as a sibling layer above the bar instead.
            seek.setThumb(null);
            seek.setThumbOffset(0);
            seek.setProgressTintList(null);
            seek.setProgressBackgroundTintList(null);
            seek.setThumbTintList(null);
            seek.setSplitTrack(false);
            seek.setPadding(Ui.dp(ctx, 10), 0, Ui.dp(ctx, 10), 0);
            seek.setMinimumHeight(0);
        } else {
            int thickness = Ui.dp(ctx, 4), radius = Ui.dp(ctx, 2);
            android.graphics.drawable.GradientDrawable track = Ui.round(0x59FFFFFF, radius);
            track.setSize(1, thickness);
            android.graphics.drawable.GradientDrawable filled = Ui.round(0xFFFFFFFF, radius);
            filled.setSize(1, thickness);
            android.graphics.drawable.ClipDrawable clip = new android.graphics.drawable.ClipDrawable(
                    filled, android.view.Gravity.START,
                    android.graphics.drawable.ClipDrawable.HORIZONTAL);
            android.graphics.drawable.GradientDrawable buffered = Ui.round(0x8CFFFFFF, radius);
            buffered.setSize(1, thickness);
            android.graphics.drawable.ClipDrawable clipBuffered = new android.graphics.drawable.ClipDrawable(
                    buffered, android.view.Gravity.START,
                    android.graphics.drawable.ClipDrawable.HORIZONTAL);
            android.graphics.drawable.LayerDrawable layers = new android.graphics.drawable.LayerDrawable(
                    new Drawable[]{track, clipBuffered, clip});
            layers.setId(0, android.R.id.background);
            layers.setId(1, android.R.id.secondaryProgress);
            layers.setId(2, android.R.id.progress);
            for (int i = 0; i < 3; i++) {
                layers.setLayerHeight(i, thickness);
                layers.setLayerGravity(i, android.view.Gravity.CENTER_VERTICAL);
            }
            seek.setProgressDrawable(layers);
            android.graphics.drawable.GradientDrawable thumb = Ui.round(0xFFFFFFFF, Ui.dp(ctx, 7));
            thumb.setSize(Ui.dp(ctx, 14), Ui.dp(ctx, 14));
            seek.setThumb(thumb);
            seek.setThumbOffset(Ui.dp(ctx, 7));
            seek.setThumbTintList(android.content.res.ColorStateList.valueOf(0xFFFFFFFF));
            seek.setProgressTintList(android.content.res.ColorStateList.valueOf(0xFFFFFFFF));
            seek.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(0x66FFFFFF));
            seek.setSplitTrack(false);
            seek.setPadding(Ui.dp(ctx, 10), 0, Ui.dp(ctx, 10), 0);
            seek.setMinimumHeight(0);
        }
        seek.requestLayout();
        seek.invalidate();
    }

    /* ------------------------------------------------------------- grass band */

    /** A rounded meadow strip: green gradient plus a row of blades along the top edge. */
    private static final class GrassDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint blade = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final float radius;
        private final boolean played;
        private final float[] bladeX;
        private final float[] bladeH;
        private int tint = 0;

        GrassDrawable(float radius, boolean played) {
            this.radius = radius;
            this.played = played;
            // Deterministic blades: the pattern must not flicker between frames.
            Random random = new Random(0xC0FFEE);
            bladeX = new float[26];
            bladeH = new float[26];
            for (int i = 0; i < bladeX.length; i++) {
                bladeX[i] = random.nextFloat();
                bladeH[i] = 0.35f + random.nextFloat() * 0.65f;
            }
            paint.setStyle(Paint.Style.FILL);
            blade.setStyle(Paint.Style.STROKE);
            blade.setStrokeCap(Paint.Cap.ROUND);
        }

        void tint(int color) { tint = color; invalidateSelf(); }

        @Override public void draw(Canvas canvas) {
            Rect b = getBounds();
            if (b.width() <= 0 || b.height() <= 0) return;
            path.reset();
            path.addRoundRect(b.left, b.top + b.height() * 0.28f, b.right, b.bottom,
                    radius, radius, Path.Direction.CW);
            if (tint != 0) {
                paint.setColor(tint);
                canvas.drawPath(path, paint);
            } else if (played) {
                // Mowed, sunlit strip: brighter and slightly yellow at the top.
                paint.setShader(new android.graphics.LinearGradient(0, b.top, 0, b.bottom,
                        0xFFB7E86A, 0xFF5FAE33, android.graphics.Shader.TileMode.CLAMP));
                canvas.drawPath(path, paint);
                paint.setShader(null);
            } else {
                paint.setShader(new android.graphics.LinearGradient(0, b.top, 0, b.bottom,
                        0xFF74C043, 0xFF3B7A22, android.graphics.Shader.TileMode.CLAMP));
                canvas.drawPath(path, paint);
                paint.setShader(null);
            }
            // Blades along the top lip, so the bar reads as grass and not a green pill.
            if (!played) {
                blade.setColor(tint != 0 ? 0x33FFFFFF : 0xFF8FD65A);
                blade.setStrokeWidth(Math.max(1f, b.height() * 0.10f));
                float baseY = b.top + b.height() * 0.30f;
                float maxH = b.height() * 0.34f;
                for (int i = 0; i < bladeX.length; i++) {
                    float x = b.left + b.width() * bladeX[i];
                    float h = maxH * bladeH[i];
                    canvas.drawLine(x, baseY, x + h * 0.35f, baseY - h, blade);
                }
            }
        }

        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter cf) { paint.setColorFilter(cf); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    /* -------------------------------------------------------------- rainbow */

    /**
     * Full-width spectrum. It is wrapped in a ClipDrawable, so the visible slice always shows
     * the colours belonging to that part of the timeline rather than restarting at red.
     */
    private static final class RainbowDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float radius;

        RainbowDrawable(float radius) { this.radius = radius; }

        @Override public void draw(Canvas canvas) {
            Rect b = getBounds();
            if (b.width() <= 0 || b.height() <= 0) return;
            float band = Math.max(1f, b.height());
            paint.setShader(new android.graphics.LinearGradient(b.left, 0, b.right, 0,
                    new int[]{0xFFFF5A5A, 0xFFFFA54A, 0xFFFFE34A, 0xFF5BE07A,
                            0xFF4AC8FF, 0xFF6A7BFF, 0xFFC06AFF, 0xFFFF5AC8},
                    null, android.graphics.Shader.TileMode.CLAMP));
            canvas.drawRoundRect(b.left, b.top, b.right, b.bottom, band / 2f, band / 2f, paint);
            paint.setShader(null);
            // A soft top highlight keeps it from looking like flat plastic.
            Paint gloss = new Paint(Paint.ANTI_ALIAS_FLAG);
            gloss.setShader(new android.graphics.LinearGradient(0, b.top, 0, b.bottom,
                    0x38FFFFFF, 0x00FFFFFF, android.graphics.Shader.TileMode.CLAMP));
            canvas.drawRoundRect(b.left, b.top, b.right, b.bottom, band / 2f, band / 2f, gloss);
        }

        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter cf) { paint.setColorFilter(cf); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    /* ------------------------------------------------------------ gif thumb */

    /** Animated GIF thumb: the running sticker, ticking only while it is attached and visible. */
    static final class GifThumb extends Drawable implements Runnable {
        private static final String DEFAULT_ASSET = "shin-running.gif";
        private Movie movie;
        private final int size;
        private long started;
        private boolean running;
        private int alpha = 255;
        /*
         * Sticker GIFs carry transparent padding, so drawing the raw frame leaves the
         * character hovering above the bar. These are the opaque bounds of the artwork as
         * fractions of the frame, measured once at load.
         */
        private float boxL, boxT, boxR = 1f, boxB = 1f;

        static Drawable create(Context ctx, int size) {
            return create(ctx, DEFAULT_ASSET, size);
        }

        static Drawable create(Context ctx, String asset, int size) {
            try {
                byte[] data = readAll(ctx.getAssets().open(asset));
                Movie m = Movie.decodeByteArray(data, 0, data.length);
                if (m == null || m.width() <= 0) return null;
                GifThumb thumb = new GifThumb(m, size);
                thumb.measureInk(data, m.width(), m.height());
                return thumb;
            } catch (Throwable t) {
                return null;
            }
        }

        private static byte[] readAll(InputStream in) throws java.io.IOException {
            try (InputStream input = in; java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = input.read(buf)) > 0) out.write(buf, 0, n);
                return out.toByteArray();
            }
        }

        /** Opaque bounds of the first frame, in frame fractions. */
        private void measureInk(byte[] data, int w, int h) {
            try {
                android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
                o.inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888;
                android.graphics.Bitmap bmp = android.graphics.BitmapFactory.decodeByteArray(data, 0, data.length, o);
                if (bmp == null) return;
                int left = w, top = h, right = 0, bottom = 0;
                for (int y = 0; y < bmp.getHeight(); y += 2) {
                    for (int x = 0; x < bmp.getWidth(); x += 2) {
                        if (android.graphics.Color.alpha(bmp.getPixel(x, y)) > 24) {
                            if (x < left) left = x;
                            if (x > right) right = x;
                            if (y < top) top = y;
                            if (y > bottom) bottom = y;
                        }
                    }
                }
                bmp.recycle();
                if (right > left && bottom > top) {
                    boxL = left / (float) w;
                    boxT = top / (float) h;
                    boxR = (right + 1) / (float) w;
                    boxB = (bottom + 1) / (float) h;
                }
            } catch (Throwable ignored) {
                // keep the full frame when measurement fails
            }
        }

        private GifThumb(Movie movie, int size) {
            this.movie = movie;
            this.size = Math.max(1, size);
        }

        @Override public void draw(Canvas canvas) {
            if (movie == null) return;
            Rect b = getBounds();
            int duration = movie.duration();
            if (duration <= 0) duration = 1200;
            if (!running) {
                running = true;
                started = SystemClock.uptimeMillis();
                scheduleSelf(this, started + 33);
            }
            long now = SystemClock.uptimeMillis();
            movie.setTime((int) ((now - started) % duration));
            int save = canvas.save();
            float fw = movie.width(), fh = movie.height();
            float inkW = Math.max(0.05f, (boxR - boxL)) * fw;
            float inkH = Math.max(0.05f, (boxB - boxT)) * fh;
            float scale = Math.min(b.width() / inkW, b.height() / inkH);
            // Place the artwork, not the padded frame: its bottom edge lands on bounds.bottom.
            float drawW = fw * scale, drawH = fh * scale;
            float x = b.left + (b.width() - inkW * scale) / 2f - boxL * drawW;
            float y = b.bottom - boxB * drawH;
            canvas.translate(x, y);
            canvas.scale(scale, scale);
            if (alpha < 255) {
                // Movie has no alpha API; a translucent paint is not available either, so the
                // clamp keeps it simple: draw normally once the bar is dimmed.
            }
            movie.draw(canvas, 0, 0);
            canvas.restoreToCount(save);
        }

        @Override public void run() {
            invalidateSelf();
            scheduleSelf(this, SystemClock.uptimeMillis() + 33);
        }

        @Override public int getIntrinsicWidth() { return size; }
        @Override public int getIntrinsicHeight() { return size; }
        @Override public void setAlpha(int a) { alpha = a; }
        @Override public void setColorFilter(ColorFilter cf) { }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
