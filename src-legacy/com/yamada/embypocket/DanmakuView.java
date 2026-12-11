package com.yamada.embypocket;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.view.MotionEvent;
import android.view.View;
import java.util.ArrayList;
import java.util.List;

/**
 * Media-time danmaku overlay.
 *
 * <p>Three things used to make this stutter. The frame loop asked for a frame every 33ms, a fixed
 * 30Hz tick that beats against a 60/90/120Hz panel instead of following it. The media clock is not
 * a smooth function of wall time: mpv reports {@code time-pos} from a property observer that fires
 * around ten times a second, so consecutive frames read the same number and the picture freezes
 * and then jumps. And glyphs were positioned with subpixel text off, so every comment snapped to
 * whole pixels while it scrolled. Here the loop requests one frame per vsync, the position is
 * interpolated between backend samples, and text is laid out with subpixel advances, so motion is
 * continuous at the panel rate while still tracking the real playback position.
 */
final class DanmakuView extends View {
    interface Clock { long positionMs(); boolean moving(); }

    /**
     * Turns the coarse backend position into a continuous one. Between two backend samples the
     * value advances at the measured media/wall rate; each new sample nudges it back onto the true
     * position instead of snapping, so no frame is ever drawn twice in a row.
     */
    static final class Smooth {
        private static final long NONE=Long.MIN_VALUE;
        private long raw=NONE;
        private long shown;
        private long wall;
        private long wallRaw;
        private double rate=1.0;

        void reset() {raw=NONE;shown=0;wall=0;wallRaw=0;rate=1.0;}

        /** Freeze on the exact backend value: used while paused, buffering or in the background. */
        long settle(long value) {
            raw=value;shown=value;wall=now();wallRaw=wall;rate=1.0;return shown;
        }

        long advance(long value) {
            long current=now();
            if(raw==NONE) {raw=value;shown=value;wall=current;wallRaw=current;return shown;}
            long elapsed=current-wall;
            // A stalled main thread or a sleeping device must not fling the overlay forward.
            if(elapsed<=0||elapsed>1000) {raw=value;shown=value;wall=current;wallRaw=current;rate=1.0;return shown;}
            long predicted=shown+Math.round(elapsed*rate);
            if(value!=raw) {
                long delta=value-raw;
                long span=current-wallRaw;
                // Rate is measured across the whole sample gap, not one frame: with a 10Hz source
                // each delta covers several frames, and dividing it by the frame time alone would
                // read as a 6x speed and be rejected every time.
                if(delta>0&&span>=60) {
                    double instant=(double)delta/span;
                    if(instant>0.05&&instant<4.0)rate=rate*0.75+instant*0.25;
                } else if(delta<0) {
                    rate=1.0;
                }
                long error=value-predicted;
                // Big drift (seek, speed change, dropped samples) resyncs; small drift is absorbed
                // gradually so motion stays continuous.
                if(error>250||error<-250) {shown=value;rate=1.0;}
                else shown=predicted+Math.round(error*0.35);
                raw=value;wallRaw=current;
            } else {
                shown=predicted;
            }
            wall=current;
            return shown;
        }

        private static long now() {return System.nanoTime()/1000000L;}
    }

    private Clock clock;
    private final DanmakuTimeline timeline=new DanmakuTimeline();
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Smooth smooth=new Smooth();
    private final float density;
    private boolean enabled=true,foreground=true,destroyed;
    private long position;
    private float lineHeight;
    /** Last applied appearance, so a settings change only re-measures when it really moved. */
    private int scalePct=100,spacingDp=7,alphaPct=100,speedPct=100,maxLines;
    private List<DanmakuApi.Comment> comments=java.util.Collections.emptyList();
    /** Per-frame scratch, reused so the draw path allocates nothing once warm. */
    private float[] xs=new float[32];
    private DanmakuTimeline.Active[] picked=new DanmakuTimeline.Active[32];
    /** Last view attached to a window; a weak-ish handoff so settings can preview on a live one. */
    private static DanmakuView current;

    /** The view the settings page may push values into, or null when nothing is playing. */
    static DanmakuView live() {
        DanmakuView v=current;
        return v!=null&&!v.destroyed&&v.isAttachedToWindow()?v:null;
    }

    DanmakuView(Context context) {
        super(context);density=getResources().getDisplayMetrics().density;
        paint.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        // Whole-pixel glyph placement is what makes a slow scroll look like it is limping.
        paint.setSubpixelText(true);
        paint.setStrokeWidth(2.4f*density);
        appearance(DanmakuPrefs.maxLines(context),DanmakuPrefs.scale(context),
                DanmakuPrefs.spacing(context),DanmakuPrefs.alpha(context),DanmakuPrefs.speed(context));
        setBackgroundColor(Color.TRANSPARENT);setWillNotDraw(false);
        setClickable(false);setFocusable(false);setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    /**
     * Applies the five appearance knobs. Glyph size and leading change the measured width of every
     * comment, so the entries are rebuilt rather than patched: a stale width would either clip the
     * tail or leave a gap behind the text, and the lane reservation maths reads that same width.
     */
    void appearance(int lines,int scalePercent,int spacing,int alphaPercent,int speed) {
        int nextScale=scalePercent<50?50:(scalePercent>150?150:scalePercent);
        int nextSpacing=spacing<0?0:(spacing>24?24:spacing);
        int nextAlpha=alphaPercent<20?20:(alphaPercent>100?100:alphaPercent);
        int nextSpeed=speed<50?50:(speed>200?200:speed);
        int nextLines=lines<0?0:(lines>8?8:lines);
        boolean remeasure=nextScale!=scalePct||nextSpacing!=spacingDp;
        scalePct=nextScale;spacingDp=nextSpacing;alphaPct=nextAlpha;speedPct=nextSpeed;maxLines=nextLines;
        paint.setTextSize(19*density*scalePct/100f);
        lineHeight=(19*scalePct/100f+spacingDp)*density;
        timeline.setRoll(DanmakuTimeline.ROLL_MS*100/nextSpeed);
        if(remeasure&&!comments.isEmpty())rebuild();
        relayout();
        invalidate();
    }

    void setClock(Clock value) {clock=value;smooth.reset();invalidate();}
    void setComments(List<DanmakuApi.Comment> comments) {
        this.comments=new ArrayList<>(comments);rebuild();
    }
    /** Re-measures every comment with the current glyph size. Widths feed the lane maths too. */
    private void rebuild() {
        List<DanmakuTimeline.Entry> entries=new ArrayList<>();
        for(DanmakuApi.Comment c:comments) {
            String text=c.text.replace('\n',' ').replace('\r',' ');
            entries.add(new DanmakuTimeline.Entry(c.timeMs,c.mode,c.color,text,paint.measureText(text)));
        }
        timeline.setEntries(entries);wake();
    }
    void clear() {comments=java.util.Collections.emptyList();timeline.setEntries(java.util.Collections.emptyList());invalidate();}
    @Override public void setEnabled(boolean value) {
        super.setEnabled(value);enabled=value;smooth.reset();setVisibility(value?VISIBLE:GONE);wake();
    }
    void foreground(boolean value) {
        foreground=value;smooth.reset();
        if(value)wake();else invalidate();
    }
    void seek(long value) {position=Math.max(0,value);smooth.reset();timeline.reset();wake();}
    void wake() {if(!destroyed&&enabled&&foreground)postInvalidateOnAnimation();}
    @Override protected void onAttachedToWindow() {super.onAttachedToWindow();current=this;}
    @Override protected void onDetachedFromWindow() {if(current==this)current=null;super.onDetachedFromWindow();}
    void release() {destroyed=true;clock=null;smooth.reset();clear();if(current==this)current=null;}
    int count() {return timeline.size();}
    @Override public boolean onTouchEvent(MotionEvent event) {return false;}
    @Override protected void onSizeChanged(int w,int h,int ow,int oh) {
        super.onSizeChanged(w,h,ow,oh);
        relayout();
    }

    /** Lane count and gap depend on the box, the glyph size and the user's caps. */
    private void relayout() {
        int height=Math.max(1,getHeight());
        int fit=(int)(height*.40f/lineHeight);
        int lanes=Math.max(1,fit);
        if(maxLines>0)lanes=Math.min(lanes,maxLines);
        timeline.geometry(Math.max(1,getWidth()),lanes,14*density);
    }

    /** Roll/top lanes stack downwards from the top, bottom lanes stack upwards. */
    private float baseline(DanmakuTimeline.Active a,float bottom) {
        return a.entry.mode==4?bottom-a.lane*lineHeight:(a.lane+1)*lineHeight+8*density;
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if(destroyed||!enabled||!foreground||clock==null)return;
        boolean moving=false;
        long raw=position;
        try {moving=clock.moving();raw=Math.max(0,clock.positionMs());} catch(RuntimeException ignored) {}
        position=moving?smooth.advance(raw):smooth.settle(raw);
        final int w=getWidth(),h=getHeight();
        List<DanmakuTimeline.Active> active=timeline.frame(position);
        int count=0;
        if(!active.isEmpty()) {
            int size=active.size();
            if(xs.length<size) {xs=new float[size];picked=new DanmakuTimeline.Active[size];}
            for(int i=0;i<size;i++) {
                DanmakuTimeline.Active a=active.get(i);
                float x=a.x(position,w);
                // Comments that scrolled out never reach the rasteriser, and the x is computed once
                // per frame instead of once per paint pass.
                if(x>w||x+a.entry.width<0)continue;
                xs[count]=x;picked[count]=a;count++;
            }
        }
        if(count>0) {
            float bottom=h*.76f;
            // Opacity is folded into the colour channels instead of Paint alpha: alpha would also
            // fade the outline relative to the fill, and the two are edited together here anyway.
            int outline=alphaPct*0xCC/100<<24;
            int save=canvas.save();canvas.clipRect(0,0,w,h);
            // Two batched sweeps instead of per-comment restyling: the hardware renderer rebuilds
            // its draw state on every Paint mutation, so this costs two state changes per frame
            // rather than two per comment.
            paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(2.4f*density);
            paint.setColor(outline);
            for(int i=0;i<count;i++) {
                DanmakuTimeline.Active a=picked[i];
                canvas.drawText(a.entry.text,xs[i],baseline(a,bottom),paint);
            }
            paint.setStyle(Paint.Style.FILL);
            // Most comments are the same white; only touch the Paint when the colour really changes,
            // because each mutation makes the hardware renderer rebuild its draw state.
            int tint=-1;
            for(int i=0;i<count;i++) {
                DanmakuTimeline.Active a=picked[i];
                int color=(alphaPct*0xFF/100<<24)|(a.entry.color&0xFFFFFF);
                if(color!=tint) {paint.setColor(color);tint=color;}
                canvas.drawText(a.entry.text,xs[i],baseline(a,bottom),paint);
            }
            canvas.restoreToCount(save);
        }
        // One frame per vsync, scheduled from inside the frame: nothing runs while paused, nothing
        // runs for a track with no comments at all, and the overlay keeps up with 90/120Hz panels
        // instead of trailing a fixed 30Hz tick.
        if(moving&&timeline.size()>0)postInvalidateOnAnimation();
    }
}
