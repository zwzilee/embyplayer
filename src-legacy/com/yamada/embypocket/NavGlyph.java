package com.yamada.embypocket;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/** Small vector glyphs kept above, and independent from, the glass material. */
final class NavGlyph extends Drawable {
    private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint solid = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path outline = new Path();
    private final Path play = new Path();
    private final int kind;
    NavGlyph(int kind) {
        this(kind, 1.65f);
    }
    NavGlyph(int kind, float stroke) {
        this.kind = kind;
        ink.setColor(0xFFFFFFFF);
        solid.setColor(0xFFFFFFFF);
        solid.setStyle(Paint.Style.FILL);
        ink.setStyle(Paint.Style.STROKE);
        setStrokeWidth(stroke);
        ink.setStrokeCap(Paint.Cap.ROUND);
        ink.setStrokeJoin(Paint.Join.ROUND);
        if (kind == 0) {
            outline.moveTo(3, 10.5f); outline.lineTo(12, 3.5f); outline.lineTo(21, 10.5f);
            outline.moveTo(5, 9); outline.lineTo(5, 20); outline.lineTo(9, 20);
            outline.lineTo(9, 14); outline.lineTo(15, 14); outline.lineTo(15, 20);
            outline.lineTo(19, 20); outline.lineTo(19, 9);
        } else if (kind == 1) {
            // Watch / resume: a play disc instead of the old heart.
            outline.addCircle(12, 12, 8.4f, Path.Direction.CW);
            play.moveTo(10.2f, 7.8f); play.lineTo(16.6f, 12f); play.lineTo(10.2f, 16.2f);
            play.close();
        } else if (kind == 3) {
            for (int i = 0; i < 48; i++) {
                double a = i * Math.PI / 24.0 - Math.PI / 2.0;
                float r = (i % 6 == 0 || i % 6 == 5) ? 7.3f : 9.0f;
                float x = 12 + (float) Math.cos(a) * r, y = 12 + (float) Math.sin(a) * r;
                if (i == 0) outline.moveTo(x, y); else outline.lineTo(x, y);
            }
            outline.close();
            outline.addCircle(12, 12, 3.0f, Path.Direction.CW);
        }
    }
    /** Stroke is expressed in the glyph's 24-unit viewport, independent of dp size. */
    void setStrokeWidth(float width) {
        if (Float.isNaN(width) || Float.isInfinite(width)) width = 1.65f;
        ink.setStrokeWidth(Math.max(0.5f, Math.min(5f, width)));
        invalidateSelf();
    }
    @Override public void draw(Canvas canvas) {
        int save = canvas.save();
        canvas.translate(getBounds().left, getBounds().top);
        canvas.scale(getBounds().width() / 24f, getBounds().height() / 24f);
        if (kind == 2) {
            for (int i = 0; i < 2; i++) {
                float y = 4 + i * 9;
                canvas.drawRoundRect(new RectF(3.5f, y, 20.5f, y + 6.5f), 1.6f, 1.6f, ink);
                canvas.drawLine(7, y + 3.25f, 7.05f, y + 3.25f, ink);
                canvas.drawLine(13, y + 3.25f, 17, y + 3.25f, ink);
            }
        } else {
            canvas.drawPath(outline, ink);
            if (kind == 1) canvas.drawPath(play, solid);
        }
        canvas.restoreToCount(save);
    }
    @Override public void setAlpha(int alpha) { ink.setAlpha(alpha); solid.setAlpha(alpha); invalidateSelf(); }
    @Override public void setColorFilter(ColorFilter filter) {
        ink.setColorFilter(filter); solid.setColorFilter(filter); invalidateSelf();
    }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
