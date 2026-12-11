package com.yamada.embypocket;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.RuntimeShader;
import android.graphics.Shader;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;

/** Kept separate so Android 24-32 never need to resolve RuntimeShader. */
final class LiquidGpu implements Glass.Painter {
    // Cache immutable AGSL text only. Each painter owns its mutable uniform state.
    private static volatile String materialSource;
    private final RuntimeShader material;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final float density;
    private final float[] uniforms = new float[28];
    /** Frost material: wide diffusion, matte edge; survives across draws. */
    private boolean frost;
    /** Input texture is already diffused; the aperture collapses to a single tap. */
    private boolean diffused;
    private final int[] colors = new int[2];
    private final boolean[] colorSet = new boolean[2];
    private BitmapShader scene;
    private Bitmap snapshotBitmap;
    private int snapshotGeneration;
    // Package-private source-level counters; no timers/logging in the draw path.
    long uniformWrites, snapshotBinds, drawCalls;

    LiquidGpu(Context context) {
        density = context.getResources().getDisplayMetrics().density;
        Arrays.fill(uniforms, Float.NaN);
        material = new RuntimeShader(source(context));
        material.setFloatUniform("pixelDensity", density);
        uniformWrites++;
        paint.setShader(material);
    }

    static String source(Context context) {
        String cached = materialSource;
        if (cached != null) return cached;
        synchronized (LiquidGpu.class) {
            if (materialSource != null) return materialSource;
            try (InputStream in = context.getAssets().open("liquid/material.agsl");
                 ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] chunk = new byte[4096];
                int n;
                while ((n = in.read(chunk)) != -1) out.write(chunk, 0, n);
                materialSource = out.toString("UTF-8");
                return materialSource;
            } catch (IOException ex) {
                throw new IllegalStateException("Liquid material asset is missing", ex);
            }
        }
    }

    private void scalar(String name, int index, float value) {
        if (uniforms[index] == value) return;
        material.setFloatUniform(name, value);
        uniforms[index] = value; uniformWrites++;
    }
    private void pair(String name, int index, float x, float y) {
        if (uniforms[index] == x && uniforms[index + 1] == y) return;
        material.setFloatUniform(name, x, y);
        uniforms[index] = x; uniforms[index + 1] = y; uniformWrites++;
    }
    private void vector(String name, int index, float x, float y, float z, float w) {
        if (uniforms[index] == x && uniforms[index + 1] == y
                && uniforms[index + 2] == z && uniforms[index + 3] == w) return;
        material.setFloatUniform(name, x, y, z, w);
        uniforms[index] = x; uniforms[index + 1] = y;
        uniforms[index + 2] = z; uniforms[index + 3] = w; uniformWrites++;
    }
    private void color(String name, int index, int value) {
        if (colorSet[index] && colors[index] == value) return;
        material.setColorUniform(name, value);
        colors[index] = value; colorSet[index] = true; uniformWrites++;
    }

    @Override public void snapshot(Bitmap bitmap, float sx, float sy, float padding) {
        snapshotRegion(bitmap,sx,sy,padding,padding);
    }
    void snapshotRegion(Bitmap bitmap,float sx,float sy,float offsetX,float offsetY) {
        int generation = bitmap.getGenerationId();
        if (snapshotBitmap != bitmap || snapshotGeneration != generation) {
            // A new capture is a new texture, not a new RuntimeShader or a CPU blur.
            // Never mutate/recycle a bitmap already published to RenderThread.
            if (snapshotBitmap != bitmap) {
                scene = new BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                scene.setFilterMode(BitmapShader.FILTER_MODE_LINEAR);
            }
            material.setInputShader("backdrop", scene);
            snapshotBitmap = bitmap; snapshotGeneration = generation; snapshotBinds++;
        }
        vector("captureMap", 20, sx, sy, offsetX, offsetY);
    }

    @Override public void draw(Canvas canvas, RectF bounds, float radius, Theme theme,
                              float pressure, float touchX, float touchY, boolean selection) {
        if (snapshotBitmap == null || bounds.isEmpty()) return;
        radius = Glass.roundedRadius(radius, bounds.width(), bounds.height());
        float shortSide = Math.min(bounds.width(), bounds.height());
        float band = shortSide * Glass.bounded(theme.glassEdge, 0.04f, 0.30f);
        band = Math.min(Math.max(band, 2.5f * density), shortSide * 0.42f);
        float bend = theme.glassRefract ? Glass.bounded(theme.glassBend, 0f, 2f) : 0f;
        if (selection && theme.glassRefract) bend = Math.min(bend * 1.15f + 0.10f, 2f);
        vector("shape", 0, bounds.left, bounds.top, bounds.width(), bounds.height());
        scalar("radius", 4, radius);
        scalar("edgeWidth", 5, band);
        scalar("refraction", 6, bend * (1f + pressure * 0.12f));
        scalar("dispersion", 7, theme.glassRefract
                ? Glass.bounded(theme.glassChroma, 0f, 1f) : 0f);
        scalar("softness", 8, Glass.bounded(theme.glassBlur, 0f, 1f) * 2.8f * density);
        scalar("opacity", 9, Glass.bounded(theme.glassOpacity, 0f, 1f));
        scalar("rimStrength", 10, theme.glassRim
                ? Glass.bounded(theme.glassRimStrength, 0f, 1f) : 0f);
        scalar("shine", 11, theme.glassSpecular ? 1f : 0f);
        scalar("pressure", 12, pressure);
        // The light is constant over this surface: normalize once, not per fragment.
        float lx = -0.5527708f, ly = -0.834847f;
        if (touchX >= 0f && pressure > 0.001f) {
            float dx = touchX - bounds.centerX(), dy = touchY - bounds.centerY();
            float length = (float) Math.sqrt(dx * dx + dy * dy);
            if (length > 0.001f) {
                float blend = pressure * 0.40f;
                lx += (dx / length - lx) * blend; ly += (dy / length - ly) * blend;
                length = Math.max((float) Math.sqrt(lx * lx + ly * ly), 0.001f);
                lx /= length; ly /= length;
            }
        }
        pair("illumination", 13, lx, ly);
        scalar("selected", 15, selection ? 1f : 0f);
        scalar("frost", 16, frost ? 1f : 0f);
        // A drawer needs a wider aperture than a 30dp button: scale to the surface so the
        // frost reads the same on both, clamped so neither end looks like plain translucency
        // or like a smeared mess.
        // 0.16 puts a 44dp button at ~8dp (11px at 2.75 density is still legible edges, the
        // sweep showed 20px barely blurs) and a 250dp drawer at the 26dp cap.
        scalar("frostRadius", 17,
                Glass.frostAperturePx(Math.min(bounds.width(), bounds.height()), density));
        scalar("diffused", 18, diffused ? 1f : 0f);
        int tint = theme.glassTint;
        if (selection) tint = (tint & 0xFFFFFF) | (Math.min(80, (tint >>> 24) + 14) << 24);
        color("tint", 0, tint); color("accent", 1, theme.accent);
        // Only the inset selection lens needs an exterior shader shadow. Outer
        // panels/buttons use their real outline: no clipped rectangular tail.
        // 15dp contains the 12dp finite SDF tail plus its 2.2dp downward offset.
        float shadow = selection ? 15f * Math.max(density, 0.5f) : 1f;
        canvas.drawRect(bounds.left - shadow, bounds.top - shadow,
                bounds.right + shadow, bounds.bottom + shadow, paint);
        drawCalls++;
    }

    @Override public void setDiffused(boolean on) {
        if (diffused == on) return;
        diffused = on;
    }

    @Override public void setFrost(boolean on) {
        // The shader reads a uniform, so the switch costs one value on the next draw:
        // no shader rebuild, no snapshot invalidation, no allocation.
        if (frost == on) return;
        frost = on;
    }

    @Override public void release() {
        scene = null; snapshotBitmap = null; paint.setShader(null);
        // RuntimeShader has no close API. Old display lists retain their native
        // references; dropping this painter lets GC dispose the shader safely.
    }
}

