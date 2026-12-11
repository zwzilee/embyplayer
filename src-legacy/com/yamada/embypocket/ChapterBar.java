package com.yamada.embypocket;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/**
 * Chapter ticks for the scrub bar, the way jellyfin-web draws its chapters.
 * Positions are fractions of the runtime, so the bar keeps working while the
 * duration is still unknown (it just draws nothing).
 */
final class ChapterBar extends View {

    private final List<Float> starts = new ArrayList<>();
    private final Paint tick = new Paint(Paint.ANTI_ALIAS_FLAG);

    ChapterBar(Context c) { this(c, null); }

    ChapterBar(Context c, AttributeSet a) {
        super(c, a);
        tick.setColor(0x66FFFFFF);
        tick.setStrokeWidth(c.getResources().getDisplayMetrics().density * 1.5f);
    }

    /** Drop the 0% mark and anything at the very end; those are not chapters worth a tick. */
    static List<Float> visibleStarts(List<Float> fractions) {
        List<Float> out = new ArrayList<>();
        if (fractions != null) for (Float f : fractions) {
            if (f != null && f > 0.004f && f < 0.996f) out.add(f);
        }
        return out;
    }

    void setChapters(List<Float> fractions) {
        starts.clear();
        starts.addAll(visibleStarts(fractions));
        setVisibility(starts.isEmpty() ? GONE : VISIBLE);
        invalidate();
    }

    int count() { return starts.size(); }

    @Override protected void onDraw(Canvas canvas) {
        if (starts.isEmpty()) return;
        float h = getHeight();
        for (float f : starts) {
            float x = f * getWidth();
            canvas.drawLine(x, 0f, x, h, tick);
        }
    }
}