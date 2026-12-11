package com.yamada.embypocket;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Movie;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Animatable;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.ImageView;
import java.io.File;
import java.lang.ref.WeakReference;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Offline-only image view. Bind on the UI thread. Missing/bad icons use the server glyph.
 * Animation runs only while attached, visible, in the viewport and in a focused window.
 * API 28+: AnimatedImageDrawable; API 24-27: Movie-backed Drawable.
 */
public class ServerIconView extends ImageView {
    private static boolean eq(Object a,Object b){return a==null?b==null:a.equals(b);}
    private static final ExecutorService IO=Executors.newFixedThreadPool(2,r->{
        Thread t=new Thread(r,"server-icon-decode"); t.setDaemon(true); return t;
    });
    private static final Handler MAIN=new Handler(Looper.getMainLooper());
    private String serverId,iconId;
    private ServerIconStore.Entry boundEntry;
    private int generation;
    private boolean attached,playing,requested,resolved;
    private String renderedKey;
    private Integer defaultTint;
    private final Rect visibleRect=new Rect();
    private ViewTreeObserver observed;
    private final ViewTreeObserver.OnPreDrawListener visibilityCheck=()->{ if(!requested && shouldPlay())reload(); updatePlayback(); return true; };

    public ServerIconView(Context c) { super(c); init(); }
    public ServerIconView(Context c,AttributeSet a) { super(c,a); init(); }
    public ServerIconView(Context c,AttributeSet a,int style) { super(c,a,style); init(); }
    private void init() { setScaleType(ScaleType.FIT_CENTER); fallback(); }
    private void fallback() {
        Drawable glyph=new NavGlyph(2,1.65f);
        if(defaultTint!=null) glyph.setColorFilter(defaultTint,android.graphics.PorterDuff.Mode.SRC_IN);
        setImageDrawable(glyph);
    }
    void setDefaultTint(int color) {
        if(eq(defaultTint,color))return;
        defaultTint=color;
        if(renderedKey==null)fallback();
    }
    private static String key(ServerIconStore.Entry e){return e==null?null:e.id+"@"+e.file.getAbsolutePath();}
    private void resetBinding(){
        renderedKey=null;resolved=false;fallback();reload();
    }

    public void bindServer(String id) {
        if(eq(serverId,id)&&iconId==null&&boundEntry==null)return;
        serverId=id; iconId=null; boundEntry=null; resetBinding();
    }
    public void bindIcon(String id) {
        if(serverId==null&&eq(iconId,id)&&boundEntry==null)return;
        serverId=null; iconId=id; boundEntry=null; resetBinding();
    }
    /** Entry's file must belong to this app's private library; never initiates a network request. */
    public void bindEntry(ServerIconStore.Entry entry) {
        if(serverId==null&&iconId==null&&eq(key(boundEntry),key(entry)))return;
        serverId=null; iconId=null; boundEntry=entry; resetBinding();
    }
    public void bindPreview(ServerIconStore.Entry entry){bindEntry(entry);}
    public void bind(ServerIconStore.Entry entry) { bindEntry(entry); }
    /** Call after changing assignment to the currently bound server. */
    public void refresh() { resolved=false; reload(); }
    public void clear() { bindServer(null); }

    private void reload() {
        final int request=++generation;
        requested=false;
        if(!attached || (serverId==null&&iconId==null&&boundEntry==null)) { requested=true; return; }
        requested=true;
        final Context app=getContext().getApplicationContext();
        final String server=serverId,icon=iconId;
        final ServerIconStore.Entry direct=boundEntry;
        final String shown=renderedKey;
        final WeakReference<ServerIconView> ref=new WeakReference<>(this);
        IO.execute(()->{
            Drawable decoded=null;String next=null;boolean read=false;
            try {
                ServerIconStore.Entry entry=direct!=null?direct:
                        (server!=null?ServerIconStore.get(app,server):ServerIconStore.find(app,icon));
                read=true;
                if(entry!=null&&entry.file.isFile()&&entry.file.length()<=ServerIconStore.MAX_IMAGE_BYTES) next=key(entry);
                if(next!=null&&!eq(shown,next)) {
                    // Resolve untrusted Entry snapshots back through the private index.
                    // Entry is created only by the private store and can refer to a staged preview.
                    if(entry!=null && entry.file.isFile() && entry.file.length()<=ServerIconStore.MAX_IMAGE_BYTES) {
                        if(Build.VERSION.SDK_INT>=28) decoded=Api28.decode(entry.file);
                        else if(entry.isGif()) {
                            Movie movie=Movie.decodeFile(entry.file.getAbsolutePath());
                            if(movie!=null) decoded=new MovieDrawable(movie);
                        } else {
                            android.graphics.BitmapFactory.Options opts=new android.graphics.BitmapFactory.Options();
                            int size=Math.max(entry.width,entry.height);
                            opts.inSampleSize=1;
                            while(size/opts.inSampleSize>512) opts.inSampleSize*=2;
                            android.graphics.Bitmap b=android.graphics.BitmapFactory.decodeFile(entry.file.getAbsolutePath(),opts);
                            if(b!=null) decoded=new BitmapDrawable(app.getResources(),b);
                        }
                    }
                }
            } catch(Exception | OutOfMemoryError ignored) { /* retain fallback */ }
            final Drawable result=decoded;
            final String target=next;
            final boolean lookedUp=read;
            MAIN.post(()->{
                ServerIconView v=ref.get();
                if(v==null || !v.attached || v.generation!=request) {
                    if(result instanceof Animatable) ((Animatable)result).stop();
                    return;
                }
                v.resolved=true;
                if(result!=null){v.renderedKey=target;v.setImageDrawable(result);v.postInvalidateOnAnimation();}
                else if(lookedUp&&target==null&&v.renderedKey!=null){v.renderedKey=null;v.fallback();}
                v.updatePlayback();
            });
        });
    }
    @Override public void setImageDrawable(Drawable drawable) {
        Drawable old=getDrawable();
        if(old instanceof Animatable) ((Animatable)old).stop();
        playing=false;
        super.setImageDrawable(drawable);
        if(drawable instanceof Animatable) ((Animatable)drawable).stop();
        if(attached) updatePlayback();
    }
    private boolean shouldPlay() {
        return attached && getWindowVisibility()==VISIBLE && hasWindowFocus() && isShown()
                && getAlpha()>0f && getWidth()>0 && getHeight()>0
                && getGlobalVisibleRect(visibleRect) && !visibleRect.isEmpty();
    }
    private void updatePlayback() {
        Drawable d=getDrawable(); boolean active=shouldPlay();
        if(!(d instanceof Animatable)) { playing=false; return; }
        if(active && !playing) { ((Animatable)d).start(); playing=true; }
        else if(!active && playing) { ((Animatable)d).stop(); playing=false; }
    }
    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow(); attached=true;
        observed=getViewTreeObserver(); observed.addOnPreDrawListener(visibilityCheck);
        if(!resolved)reload();else updatePlayback();
    }
    @Override protected void onDetachedFromWindow() {
        attached=false; ++generation;
        if(observed!=null && observed.isAlive()) observed.removeOnPreDrawListener(visibilityCheck);
        observed=null;requested=resolved;updatePlayback();super.onDetachedFromWindow();
    }
    @Override protected void onVisibilityChanged(View changed,int visibility) {
        super.onVisibilityChanged(changed,visibility); updatePlayback();
    }
    @Override protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility); updatePlayback();
    }
    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus); updatePlayback();
    }
    @Override protected void onSizeChanged(int w,int h,int oldw,int oldh) {
        super.onSizeChanged(w,h,oldw,oldh); updatePlayback();
    }
    /** Isolated so pre-28 class verification never resolves ImageDecoder. */
    private static final class Api28 {
        static Drawable decode(File file) throws java.io.IOException {
            Drawable result=android.graphics.ImageDecoder.decodeDrawable(
                    android.graphics.ImageDecoder.createSource(file),(decoder,info,source)->{
                        int w=info.getSize().getWidth(),h=info.getSize().getHeight();
                        float scale=Math.min(1f,512f/Math.max(w,h));
                        decoder.setTargetSize(Math.max(1,Math.round(w*scale)),Math.max(1,Math.round(h*scale)));
                        decoder.setAllocator(android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE);
                        decoder.setOnPartialImageListener(error->false);
                    });
            if(result instanceof android.graphics.drawable.AnimatedImageDrawable)((android.graphics.drawable.AnimatedImageDrawable)result).setRepeatCount(android.graphics.drawable.AnimatedImageDrawable.REPEAT_INFINITE);
            return result;
        }
    }
    private static final class MovieDrawable extends Drawable implements Animatable,Runnable {
        private final Movie movie;
        private boolean running;
        private long started,elapsed;
        MovieDrawable(Movie movie) { this.movie=movie; movie.setTime(0); }
        @Override public int getIntrinsicWidth() { return movie.width(); }
        @Override public int getIntrinsicHeight() { return movie.height(); }
        @Override public void draw(Canvas canvas) {
            int duration=movie.duration(); if(duration<=0) duration=1000;
            long now=running?elapsed+SystemClock.uptimeMillis()-started:elapsed;
            movie.setTime((int)(now%duration));
            Rect b=getBounds(); int save=canvas.save();
            canvas.translate(b.left,b.top);
            canvas.scale(b.width()/(float)Math.max(1,movie.width()),b.height()/(float)Math.max(1,movie.height()));
            movie.draw(canvas,0,0); canvas.restoreToCount(save);
        }
        @Override public void start() {
            if(running) return;
            running=true; started=SystemClock.uptimeMillis(); invalidateSelf();
            scheduleSelf(this,SystemClock.uptimeMillis()+33);
        }
        @Override public void stop() {
            if(running) elapsed+=SystemClock.uptimeMillis()-started;
            running=false; unscheduleSelf(this);
        }
        @Override public boolean isRunning() { return running; }
        @Override public void run() {
            if(!running) return;
            invalidateSelf(); scheduleSelf(this,SystemClock.uptimeMillis()+33);
        }
        @Override public void setAlpha(int alpha) { /* ImageView alpha is applied by the view. */ }
        @Override public void setColorFilter(ColorFilter filter) { }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
