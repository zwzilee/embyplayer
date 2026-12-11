package com.yamada.embypocket;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.widget.ImageView;

/**
 * ImageView whose bottom edge melts into whatever is behind it.
 *
 * The artwork is drawn into an offscreen layer, then a DST_OUT alpha ramp is
 * punched over the last {@link #fade} fraction so the bitmap (not just an
 * overlay colour) loses opacity there. With a wallpaper behind the page this is
 * what removes the hard shelf under the recommendation card.
 */
final class FadeImageView extends ImageView {

    private static final int TOP = 0x00000000;
    private static final int BOTTOM = 0xFF000000;
    private static final PorterDuffXfermode OUT = new PorterDuffXfermode(PorterDuff.Mode.DST_OUT);

    private final Paint mask = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float fade = 0.24f;

    FadeImageView(Context c) { this(c, null); }
    FadeImageView(Context c, AttributeSet a) { super(c, a); mask.setXfermode(OUT); }

    void setFade(float value) {
        float next = Math.max(0f, Math.min(0.75f, value));
        if (Math.abs(next - fade) > 0.004f) { fade = next; invalidate(); }
    }

    /**
     * Fade the bottom of the artwork into the page.
     *
     * The layer is a full-view saveLayer because DST_OUT has to erase the bitmap's own
     * alpha - you cannot fade an image by painting over it. That layer is cheap on screen
     * (it goes to the GPU); it is only expensive during a glass capture, which runs on a
     * SOFTWARE canvas where saveLayer allocates a full-size offscreen bitmap per image
     * per frame. That case is handled by the early return below, not by clipping the
     * draw: an earlier attempt clipped onDraw to the ramp strip, which meant only the
     * bottom band of the artwork was painted at all and the rest of every poster, hero
     * banner and detail backdrop came out blank.
     *
     * The shader is cached: a new LinearGradient per draw is pure allocation.
     */
    private LinearGradient ramp;
    private int rampHeight = -1;
    private float rampFade = -1f;

    @Override protected void onDraw(Canvas canvas) {
        if (fade <= 0.01f || getWidth() <= 0 || getHeight() <= 0) {
            super.onDraw(canvas);
            return;
        }
        /*
         * While the glass is sampling, skip the fade entirely.
         *
         * The glass shows a heavily blurred slice of this artwork; a 24% alpha ramp into
         * the page background survives that blur as nothing. The saveLayer needed to
         * produce it, however, costs a full-size offscreen composite on a software canvas -
         * measured as the dominant per-frame cost of the capture.
         */
        if (Glass.isCapturing()) {
            super.onDraw(canvas);
            return;
        }
        float top = getHeight() * (1f - fade);
        if (ramp == null || rampHeight != getHeight() || Math.abs(rampFade - fade) > 0.001f) {
            ramp = new LinearGradient(0f, top, 0f, getHeight(), TOP, BOTTOM, Shader.TileMode.CLAMP);
            rampHeight = getHeight();
            rampFade = fade;
            mask.setShader(ramp);
        }
        // The image must be drawn into the layer over its FULL height; only the ramp rect
        // is limited to the fading strip. Clipping the draw instead erases the artwork.
        int save = canvas.saveLayer(0f, 0f, getWidth(), getHeight(), null);
        try {
            super.onDraw(canvas);
            canvas.drawRect(0f, top, getWidth(), getHeight(), mask);
        } finally {
            canvas.restoreToCount(save);
        }
    }
}