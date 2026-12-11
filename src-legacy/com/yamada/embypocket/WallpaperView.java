package com.yamada.embypocket;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Sampled wallpaper with asynchronous blur; published GPU inputs are never recycled. */
final class WallpaperView extends View {
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor(r -> new Thread(r, "studio-wallpaper"));
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Paint imagePaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Paint dim = new Paint();
    private final Rect src = new Rect(), dst = new Rect();
    private Bitmap bitmap;
    private String requested = "";
    private int generation, scrollOffset;
    private int previewBg; // opaque palette colour; zero means committed theme
    void previewBackground(int color){if(previewBg!=color){previewBg=color;visualRevision++;invalidate();}}
    private long visualRevision;
    long visualRevision(){return visualRevision;}
    private final Runnable load = () -> requestBitmap();

    WallpaperView(Context context) { super(context); UiStyle.role(this, "wallpaper"); }

    void sync() {
        previewBg=0;
        Theme theme = Theme.get();
        dim.setColor(Color.argb(Math.round(bound(theme.wallDim, 0f, .95f) * 255f), 0, 0, 0));
        String path = theme.wallpaper == null ? "" : theme.wallpaper;
        if (path.isEmpty()) {
            generation++;
            requested = "";
            bitmap = null;
            main.removeCallbacks(load);
        } else {
            File file = new File(path);
            String key = path + ":" + file.lastModified() + ":" + bound(theme.wallBlur, 0, 80)
                    + ":" + getWidth() + ":" + getHeight();
            if (!key.equals(requested)) {
                requested = key;
                generation++;
                main.removeCallbacks(load);
                main.postDelayed(load, 90);
            }
        }
        visualRevision++;invalidate();
    }

    void setScrollOffset(int offset) {
        int next = Math.max(0, offset);
        if (scrollOffset == next) return;
        scrollOffset = next;
        if (!Theme.get().wallFixed) {visualRevision++;invalidate();}
    }

    private void requestBitmap() {
        final Theme theme = Theme.get().copy();
        final int token = generation;
        final int vw = Math.max(1, getWidth()), vh = Math.max(1, getHeight());
        final String path = theme.wallpaper;
        WORK.execute(() -> {
            Bitmap result = null;
            try {
                BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(path, bounds);
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || bounds.outWidth > 32768 || bounds.outHeight > 32768)
                    throw new IllegalArgumentException("Invalid wallpaper bounds");
                BitmapFactory.Options options = new BitmapFactory.Options();
                int sample = 1;
                while (bounds.outWidth / sample > 2048 || bounds.outHeight / sample > 2048
                        || (long)(bounds.outWidth / sample) * (bounds.outHeight / sample) > 2500000L) sample *= 2;
                options.inSampleSize = sample;
                options.inPreferredConfig = Bitmap.Config.ARGB_8888;
                Bitmap decoded = BitmapFactory.decodeFile(path, options);
                if (decoded == null) throw new IllegalArgumentException("Unreadable wallpaper");
                float blur = bound(theme.wallBlur, 0f, 80f);
                if (blur > .01f) {
                    float resize = Math.min(1f, 700f / Math.max(decoded.getWidth(), decoded.getHeight()));
                    Bitmap small = Bitmap.createScaledBitmap(decoded, Math.max(1, Math.round(decoded.getWidth() * resize)),
                            Math.max(1, Math.round(decoded.getHeight() * resize)), true);
                    Bitmap working = small.copy(Bitmap.Config.ARGB_8888, true);
                    if (working == null) throw new IllegalStateException("Wallpaper buffer unavailable");
                    float scale = Math.max(vw / (float)working.getWidth(), vh / (float)working.getHeight());
                    int radius = Math.max(1, Math.min(80, Math.round(Ui.dp(getContext(), blur) / Math.max(.1f, scale))));
                    Glass.blur(working, radius, 3);
                    result = working;
                } else result = decoded;
            } catch (RuntimeException | OutOfMemoryError ex) {
                android.util.Log.w("PocketWallpaper", "Wallpaper unavailable; retaining safe background");
            }
            final Bitmap next = result;
            main.post(() -> {
                if (token != generation) return;
                bitmap = next; // Old buffers are released by RenderThread/GC, not recycle().
                visualRevision++;invalidate();
            });
        });
    }

    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); sync(); }
    @Override protected void onDetachedFromWindow() {
        main.removeCallbacks(load);
        generation++;
        requested = "";
        super.onDetachedFromWindow();
    }
    @Override protected void onSizeChanged(int w, int h, int ow, int oh) { super.onSizeChanged(w, h, ow, oh); sync(); }

    @Override protected void onDraw(Canvas canvas) {
        Theme theme = Theme.get();
        canvas.drawColor(previewBg!=0?previewBg:theme.bg);
        Bitmap image = bitmap;
        if (image == null || image.isRecycled() || getWidth() <= 0 || getHeight() <= 0) return;
        int vw = getWidth(), vh = getHeight(), bw = image.getWidth(), bh = image.getHeight();
        String mode = theme.wallSize;
        int dw, dh;
        if ("stretch".equals(mode)) { dw = vw; dh = vh; }
        else {
            float scale = "contain".equals(mode) ? Math.min(vw / (float)bw, vh / (float)bh)
                    : Math.max(vw / (float)bw, vh / (float)bh);
            if (!theme.wallFixed && !"contain".equals(mode)) scale *= 1.08f;
            dw = Math.max(1, Math.round(bw * scale)); dh = Math.max(1, Math.round(bh * scale));
        }
        int left = (vw - dw) / 2, top = (vh - dh) / 2;
        if (!theme.wallFixed && dh > vh) top -= Math.min((dh - vh) / 2, Math.round(scrollOffset * .12f));
        src.set(0, 0, bw, bh);
        dst.set(left, top, left + dw, top + dh);
        canvas.drawBitmap(image, src, dst, imagePaint);
        canvas.drawRect(0, 0, vw, vh, dim);
    }
    private static float bound(float value, float min, float max) {
        if (Float.isNaN(value) || Float.isInfinite(value)) return min;
        return Math.max(min, Math.min(max, value));
    }
}
