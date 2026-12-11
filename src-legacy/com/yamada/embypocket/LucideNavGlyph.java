package com.yamada.embypocket;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;

/**
 * Lucide 0.552.0 — Android paths converted from upstream SVGs on the 24-unit grid.
 * https://github.com/lucide-icons/lucide/tree/265770857f26c4f9c4473ee71acac42547fa9611/icons
 * Copyright Lucide Contributors / Cole Bemis (Feather); see assets/licenses/lucide.txt.
 */
final class LucideNavGlyph extends Drawable {
    static final int HOME = 0, WATCH = 1, SERVERS = 2, SETTINGS = 3, SEARCH = 4;
    private static final Path[] ICONS = makePaths();
    private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path;

    LucideNavGlyph(int kind, float width) {
        path = ICONS[kind];
        ink.setColor(0xFFFFFFFF);
        ink.setStyle(Paint.Style.STROKE);
        ink.setStrokeCap(Paint.Cap.ROUND);
        ink.setStrokeJoin(Paint.Join.ROUND);
        setStrokeWidth(width);
    }

    /** Preserve the existing theme's dp-independent stroke control. */
    void setStrokeWidth(float width) {
        if (Float.isNaN(width) || Float.isInfinite(width)) width = 1.65f;
        float next = Math.max(0.5f, Math.min(5f, width));
        if (ink.getStrokeWidth() == next) return;
        ink.setStrokeWidth(next);
        invalidateSelf();
    }

    @Override public void draw(Canvas canvas) {
        Rect b = getBounds();
        if (b.isEmpty()) return;
        int save = canvas.save();
        canvas.translate(b.left, b.top);
        canvas.scale(b.width() / 24f, b.height() / 24f);
        canvas.drawPath(path, ink);
        canvas.restoreToCount(save);
    }
    @Override public void setAlpha(int alpha) { ink.setAlpha(alpha); invalidateSelf(); }
    @Override public void setColorFilter(ColorFilter filter) { ink.setColorFilter(filter); invalidateSelf(); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }

    private static Path[] makePaths() {
        Path[] paths = new Path[5];
        Path p;
        // house.svg
        p = paths[HOME] = new Path();
        p.moveTo(15f, 21f);
        p.lineTo(15f, 13f);
        p.cubicTo(15f, 12.4477f, 14.5523f, 12f, 14f, 12f);
        p.lineTo(10f, 12f);
        p.cubicTo(9.4477f, 12f, 9f, 12.4477f, 9f, 13f);
        p.lineTo(9f, 21f);
        p.moveTo(3f, 10f);
        p.cubicTo(2.9999f, 9.4111f, 3.2592f, 8.8521f, 3.709f, 8.472f);
        p.lineTo(10.709f, 2.472f);
        p.cubicTo(11.4544f, 1.842f, 12.5456f, 1.842f, 13.291f, 2.472f);
        p.lineTo(20.291f, 8.472f);
        p.cubicTo(20.7408f, 8.8521f, 21.0001f, 9.4111f, 21f, 10f);
        p.lineTo(21f, 19f);
        p.cubicTo(21f, 20.1046f, 20.1046f, 21f, 19f, 21f);
        p.lineTo(5f, 21f);
        p.cubicTo(3.8954f, 21f, 3f, 20.1046f, 3f, 19f);
        p.lineTo(3f, 10f);
        p.close();

        // circle-play.svg
        p = paths[WATCH] = new Path();
        p.moveTo(9f, 9.003f);
        p.cubicTo(8.9989f, 8.6417f, 9.1928f, 8.3078f, 9.5073f, 8.1298f);
        p.cubicTo(9.8217f, 7.9518f, 10.2077f, 7.9572f, 10.517f, 8.144f);
        p.lineTo(15.514f, 11.141f);
        p.cubicTo(15.8166f, 11.3214f, 16.002f, 11.6477f, 16.002f, 12f);
        p.cubicTo(16.002f, 12.3523f, 15.8166f, 12.6786f, 15.514f, 12.859f);
        p.lineTo(10.517f, 15.856f);
        p.cubicTo(10.2075f, 16.0429f, 9.8213f, 16.0482f, 9.5068f, 15.87f);
        p.cubicTo(9.1923f, 15.6917f, 8.9985f, 15.3575f, 9f, 14.996f);
        p.lineTo(9f, 9.003f);
        p.close();
        p.addCircle(12f, 12f, 10f, Path.Direction.CW);

        // server.svg
        p = paths[SERVERS] = new Path();
        p.addRoundRect(2f, 2f, 22f, 10f, 2f, 2f, Path.Direction.CW);
        p.addRoundRect(2f, 14f, 22f, 22f, 2f, 2f, Path.Direction.CW);
        p.moveTo(6f, 6f);
        p.lineTo(6.01f, 6f);
        p.moveTo(6f, 18f);
        p.lineTo(6.01f, 18f);

        // settings.svg
        p = paths[SETTINGS] = new Path();
        p.moveTo(9.671f, 4.136f);
        p.cubicTo(9.7852f, 2.9348f, 10.7939f, 2.0174f, 12.0005f, 2.0174f);
        p.cubicTo(13.2071f, 2.0174f, 14.2158f, 2.9348f, 14.33f, 4.136f);
        p.cubicTo(14.3972f, 4.8959f, 14.8307f, 5.5754f, 15.4915f, 5.9567f);
        p.cubicTo(16.1523f, 6.3379f, 16.9574f, 6.3731f, 17.649f, 6.051f);
        p.cubicTo(18.7452f, 5.5533f, 20.0402f, 5.9686f, 20.6425f, 7.0111f);
        p.cubicTo(21.2448f, 8.0536f, 20.9577f, 9.3829f, 19.979f, 10.084f);
        p.cubicTo(19.3547f, 10.522f, 18.983f, 11.2369f, 18.983f, 11.9995f);
        p.cubicTo(18.983f, 12.7621f, 19.3547f, 13.477f, 19.979f, 13.915f);
        p.cubicTo(20.9577f, 14.6161f, 21.2448f, 15.9454f, 20.6425f, 16.9879f);
        p.cubicTo(20.0402f, 18.0304f, 18.7452f, 18.4457f, 17.649f, 17.948f);
        p.cubicTo(16.9574f, 17.6259f, 16.1523f, 17.6611f, 15.4915f, 18.0423f);
        p.cubicTo(14.8307f, 18.4236f, 14.3972f, 19.1031f, 14.33f, 19.863f);
        p.cubicTo(14.2158f, 21.0642f, 13.2071f, 21.9816f, 12.0005f, 21.9816f);
        p.cubicTo(10.7939f, 21.9816f, 9.7852f, 21.0642f, 9.671f, 19.863f);
        p.cubicTo(9.6039f, 19.1028f, 9.1703f, 18.423f, 8.5092f, 18.0417f);
        p.cubicTo(7.8481f, 17.6604f, 7.0427f, 17.6254f, 6.351f, 17.948f);
        p.cubicTo(5.2548f, 18.4457f, 3.9598f, 18.0304f, 3.3575f, 16.9879f);
        p.cubicTo(2.7552f, 15.9454f, 3.0423f, 14.6161f, 4.021f, 13.915f);
        p.cubicTo(4.6453f, 13.477f, 5.017f, 12.7621f, 5.017f, 11.9995f);
        p.cubicTo(5.017f, 11.2369f, 4.6453f, 10.522f, 4.021f, 10.084f);
        p.cubicTo(3.0437f, 9.3826f, 2.7574f, 8.0544f, 3.359f, 7.0127f);
        p.cubicTo(3.9606f, 5.971f, 5.254f, 5.5551f, 6.35f, 6.051f);
        p.cubicTo(7.0416f, 6.3731f, 7.8467f, 6.3379f, 8.5075f, 5.9567f);
        p.cubicTo(9.1683f, 5.5754f, 9.6018f, 4.8959f, 9.669f, 4.136f);
        p.addCircle(12f, 12f, 3f, Path.Direction.CW);

        // search.svg
        p = paths[SEARCH] = new Path();
        p.moveTo(21f, 21f);
        p.lineTo(16.66f, 16.66f);
        p.addCircle(11f, 11f, 8f, Path.Direction.CW);

        return paths;
    }
}
