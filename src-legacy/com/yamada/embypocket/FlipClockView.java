package com.yamada.embypocket;

import android.content.Context;
import android.graphics.Camera;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.view.View;

/**
 * Split-flap / scoreboard clock: every character is a card, and a character
 * that changes flips around its horizontal axis to become the next one.
 *
 * Only the cells whose glyph actually changed animate, so "00:11" -> "00:12"
 * flips one card while the rest stay put - which is what makes it read as a
 * flip board instead of a shimmering text view.
 */
final class FlipClockView extends View {

    private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Camera camera = new Camera();
    private final Matrix matrix = new Matrix();
    private final float[] widths = new float[12];

    private String text = "";
    private char[] shown = new char[0];
    private char[] target = new char[0];
    private float[] progress = new float[0];
    private long animStart;
    private boolean animating;
    private float cellWidth, textSize = 12f;
    /** Real advance per character, so spacing matches a plain TextView instead of equal cells. */
    private float[] advance = new float[0];
    private final int staggerMs = 26;
    private final int flipMs = 240;

    FlipClockView(Context c) { this(c, null); }

    FlipClockView(Context c, AttributeSet a) {
        super(c, a);
        ink.setColor(Color.WHITE);
        ink.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        camera.setLocation(0f, 0f, -8f * c.getResources().getDisplayMetrics().density);
    }

    void setTextSize(float sp) {
        float px=sp*getResources().getDisplayMetrics().scaledDensity;
        if(Math.abs(px-ink.getTextSize())<.01f) return;
        ink.setTextSize(px);
        requestLayout();
        invalidate();
    }

    void setTextColor(int color) {
        ink.setColor(color);
        invalidate();
    }

    void setStrokeWidth(float ignored) { }

    /** Which cells actually change between two readings of the same length. */
    static boolean[] changedCells(String before, String after) {
        if (before == null) before = "";
        if (after == null) after = "";
        boolean[] out = new boolean[after.length()];
        for (int i = 0; i < after.length(); i++) {
            out[i] = i >= before.length() || before.charAt(i) != after.charAt(i);
        }
        return out;
    }

    String text() { return text; }

    /** Feed the clock the formatted time; unchanged characters keep still. */
    void setText(String next) {
        if (next == null) next = "";
        if (next.equals(text)) return;
        text = next;

        if (target.length != next.length()) {
            shown = next.toCharArray();
            target = next.toCharArray();
            progress = new float[next.length()];
            java.util.Arrays.fill(progress, 1f);
            animating = false;
            requestLayout();
            invalidate();
            return;
        }
        boolean changed = false;
        boolean[] flip = changedCells(String.valueOf(target), next);
        for (int i = 0; i < next.length(); i++) {
            char c = next.charAt(i);
            if (flip[i]) {
                shown[i] = target[i];       // the glyph currently on screen
                target[i] = c;
                progress[i] = 0f;
                changed = true;
            }
        }
        if (!changed) return;
        animStart = android.os.SystemClock.uptimeMillis();
        animating = true;
        requestLayout();
        invalidate();
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        String probe = text.isEmpty() ? "00:00" : text;
        /*
         * Width is measured from the digit COUNT, using the widest digit, never from the
         * current string. Otherwise "22:23" -> "22:31" narrows by a fraction of a pixel (a 1
         * is thinner than a 3), the clock shrinks, the seek bar next to it grows, and the
         * playhead looks like it slides backwards once a second.
         */
        ink.getTextWidths(probe, widths);
        // Monospace: every digit is the same width, so the current string already gives the
        // exact slot. Only the number of characters may change the width, never the glyphs.
        float width = ink.measureText(probe);
        cellWidth = probe.isEmpty() ? 0f : width / probe.length();
        advance = new float[probe.length()];
        for (int i = 0; i < probe.length() && i < widths.length; i++) advance[i] = widths[i];
        Paint.FontMetrics fm = ink.getFontMetrics();
        int w = (int) Math.ceil(width) + getPaddingLeft() + getPaddingRight();
        int h = (int) Math.ceil(fm.descent - fm.ascent) + getPaddingTop() + getPaddingBottom();
        setMeasuredDimension(resolveSize(w, widthSpec), resolveSize(h, heightSpec));
    }

    @Override protected void onDraw(Canvas canvas) {
        if (target.length == 0) return;
        long now = android.os.SystemClock.uptimeMillis();
        Paint.FontMetrics fm = ink.getFontMetrics();
        float baseline = getPaddingTop() - fm.ascent;
        float height = fm.descent - fm.ascent;
        boolean running = false;

        float x = getPaddingLeft();
        for (int i = 0; i < target.length; i++) {
            final float cell = i < advance.length ? advance[i] : cellWidth;
            final float drawn = x;
            x += cell;
            float p = progress[i];
            if (animating && p < 1f) {
                long due = animStart + (long) i * staggerMs;
                if (now < due) {
                    running = true;
                    drawGlyph(canvas, shown[i], drawn, cell, baseline, height, 0f, 1f);
                    continue;
                }
                p = Math.min(1f, (now - due) / (float) flipMs);
                progress[i] = p;
                if (p >= 1f) shown[i] = target[i];
                else running = true;
            }
            if (p >= 1f) {
                drawGlyph(canvas, target[i], drawn, cell, baseline, height, 0f, 1f);
            } else {
                // Old card folds away (-90deg), new card folds in (+90 -> 0).
                drawGlyph(canvas, shown[i], drawn, cell, baseline, height, -90f * p, 1f - p * 0.9f);
                drawGlyph(canvas, target[i], drawn, cell, baseline, height, 90f * (1f - p), 0.1f + p * 0.9f);
            }
        }
        if (animating && !running) animating = false;
        if (running) postInvalidateOnAnimation();
    }

    private void drawGlyph(Canvas canvas, char ch, float x, float cell, float baseline, float height,
                           float angleY, float alpha) {
        if (ch == ' ' || alpha <= 0.01f) return;
        int save = canvas.save();
        if (angleY != 0f) {
            float cx=x+cell/2f,cy=getPaddingTop()+height/2f;
            camera.save();
            camera.rotateX(angleY);
            camera.getMatrix(matrix);
            camera.restore();
            matrix.preTranslate(-cx,-cy);
            matrix.postTranslate(cx,cy);
            canvas.concat(matrix);
            ink.setAlpha((int) (255 * Math.max(0f, Math.min(1f, alpha))));
            canvas.drawText(new char[]{ch}, 0, 1, x, baseline, ink);
        } else {
            ink.setAlpha((int) (255 * Math.max(0f, Math.min(1f, alpha))));
            canvas.drawText(new char[]{ch}, 0, 1, x, baseline, ink);
        }
        canvas.restoreToCount(save);
    }
}