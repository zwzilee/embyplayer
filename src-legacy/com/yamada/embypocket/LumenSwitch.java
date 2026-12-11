package com.yamada.embypocket;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.*;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.accessibility.AccessibilityNodeInfo;

/** V3: the cap, rim and every dot are functions of the same bounded phase. */
final class LumenSwitch extends View {
    interface Change { void commit(boolean day, float from); }
    private static final float W=440, H=228, CW=W*.43f, CH=H*.9f, TRAVEL=CW*1.21f;
    private final Paint ink=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path rim=new Path(), band=new Path();
    private final PathMeasure measure=new PathMeasure();
    private final BlurMaskFilter fog=new BlurMaskFilter(20,BlurMaskFilter.Blur.NORMAL), glow=new BlurMaskFilter(5,BlurMaskFilter.Blur.NORMAL);
    private final Shader trackNight=gradient(W,H,0xff070708,0xff030304,0xff080809,.65f), trackDay=gradient(W,H,0xffd8d5d1,0xffeeebe6,0xffdfdbd5,.70f);
    private final Shader capNight=gradient(CW,CH,0xff42424c,0xff29292f,0xff23232c,.50f), capDay=gradient(CW,CH,0xfffaf8f4,0xffe8e4df,0xfff3eee6,.62f);
    private final Change listener;
    private final int slop;
    private boolean day, dragging;
    private int pointer=-1;
    private float p, downX, downY, origin, scale;
    private ValueAnimator settle; interface Phase{void set(float value);} Phase phase;
    private void progress(float value){p=value;if(phase!=null)phase.set(p);invalidate();}
    private boolean stored;

    LumenSwitch(Context ctx, boolean day, float from, Change listener) {
        super(ctx); this.day=day;this.stored=day; this.listener=listener; p=Float.isNaN(from)?target():from;
        slop=ViewConfiguration.get(ctx).getScaledTouchSlop();
        setClickable(true);setFocusable(true);setContentDescription("亮色模式");
        setLayerType(LAYER_TYPE_SOFTWARE,null); // Mask filters only on this small control.
        float r=CW*.28f;
        rim.moveTo(r,0);rim.lineTo(CW-r,0);rim.arcTo(CW-2*r,0,CW,2*r,270,90,false);
        rim.lineTo(CW,CH-r);rim.arcTo(CW-2*r,CH-2*r,CW,CH,0,90,false);
        rim.lineTo(r,CH);rim.arcTo(0,CH-2*r,2*r,CH,90,90,false);
        rim.lineTo(0,r);rim.arcTo(0,0,2*r,2*r,180,90,false);rim.close();
        measure.setPath(rim,true);
    }
    private float target(){return day?1f:0f;}
    private static Shader gradient(float w,float h,int a,int b,int c,float mid){
        return new LinearGradient(0,0,w,h,new int[]{a,b,c},new float[]{0,mid,1},Shader.TileMode.CLAMP);
    }
    @Override protected void onMeasure(int ws,int hs){
        android.util.DisplayMetrics dm=getResources().getDisplayMetrics();
        int w=resolveSize(Math.round(Math.min(440*dm.density,dm.widthPixels*.64f)),ws);
        setMeasuredDimension(w,resolveSize(Math.round(w*248/460f),hs));
    }
    private void surface(Canvas c,float w,float h,float r,Shader night,Shader light){
        ink.setStyle(Paint.Style.FILL); ink.setColor(0xffffffff);ink.setShader(night);
        c.drawRoundRect(0,0,w,h,r,r,ink);
        if(p>0){ink.setShader(light);ink.setAlpha(Math.round(p*255));c.drawRoundRect(0,0,w,h,r,r,ink);}
        ink.setShader(null);ink.setAlpha(255);
    }
    @Override protected void onDraw(Canvas c){
        ink.setStrokeCap(Paint.Cap.ROUND);scale=Math.min(getWidth()/460f,getHeight()/248f);
        c.save();c.translate((getWidth()-W*scale)/2,(getHeight()-H*scale)/2);c.scale(scale,scale);
        ink.setStyle(Paint.Style.FILL);ink.setColor(0x33000000);ink.setMaskFilter(glow);
        c.drawRoundRect(1,4,W+1,H+4,70,70,ink);ink.setMaskFilter(null);
        surface(c,W,H,70,trackNight,trackDay);
        c.translate(W*.025f+p*TRAVEL,H*.05f);
        ink.setColor(0x66000000);ink.setMaskFilter(glow);c.drawRoundRect(0,3,CW,CH+3,53,53,ink);ink.setMaskFilter(null);
        surface(c,CW,CH,53,capNight,capDay);
        ink.setStyle(Paint.Style.STROKE);ink.setStrokeWidth(1.4f);ink.setColor(0x55ffffff);c.drawPath(rim,ink);
        float length=measure.getLength(), start=(1.66f-.75f*p)%1f*length, end=start+.30f*length;
        band.rewind();measure.getSegment(start,Math.min(end,length),band,true);
        if(end>length)measure.getSegment(0,end-length,band,false);
        int tint=Color.rgb(Math.round(153+102*p),Math.round(163+27*p),Math.round(255-188*p));
        ink.setStrokeCap(Paint.Cap.ROUND);ink.setColor(tint);ink.setAlpha(222);ink.setStrokeWidth(30);ink.setMaskFilter(fog);c.drawPath(band,ink);
        ink.setAlpha(255);ink.setStrokeWidth(11);ink.setMaskFilter(glow);c.drawPath(band,ink);
        ink.setMaskFilter(null);ink.setStrokeWidth(2.8f);ink.setColor(Color.rgb(Math.round(240+15*p),Math.round(244-p),Math.round(255-56*p)));c.drawPath(band,ink);
        ink.setStyle(Paint.Style.FILL);c.translate(CW*.5f,CH*.5f);c.scale(CW*.54f/200,CH*.54f/200);
        drawDots(c);c.restore();
    }
    private void drawDots(Canvas c){
        float t=4*p*(1-p);int k=Math.round(249-141*p);
        for(int y=-10;y<=10;y++)for(int x=-10;x<=10;x++){
            float moon=Math.hypot(x+1,y-.5)<7.6?(Math.hypot(x-2.6,y+2.6)>6.5?1:.13f):0;
            if((y==-8&&x>=7&&x<=9)||(x==8&&(y==-9||y==-7))||(x==4&&y==-10)||(x==9&&y==-3))moon=.76f;
            double r=Math.hypot(x,y);
            float sun=r<4.3||(r>5.7&&r<8.8&&Math.abs(Math.sin(4*Math.atan2(y,x)))<.22)?1:0;
            float alpha=moon+(sun-moon)*p;if(alpha<.01f)continue;
            double hash=Math.sin(x*23.31+y*39.13)*91, sx=Math.sin(hash);
            ink.setColor(Color.argb(Math.round(255*alpha*(1-.18f*t)),k,k-2,k-4));
            c.save();c.translate(x*9+(float)sx*23*t,y*9+(float)Math.cos(hash)*23*t);
            c.rotate((float)Math.toDegrees(t*sx*1.7));c.drawRect(-3.9f,-3.9f,3.9f,3.9f,ink);c.restore();
        }
    }
    private void stop(){if(settle!=null){settle.removeAllListeners();settle.cancel();settle=null;}}
    private void snap(){
        stop();float v=target();if(p==v){finishChoice();return;}
        settle=ValueAnimator.ofFloat(p,v);settle.setDuration(Math.round(510*Math.max(.22f,Math.abs(v-p))));
        settle.setInterpolator(u->u*u*(3-2*u));
        settle.addUpdateListener(a->{progress((float)a.getAnimatedValue());});settle.addListener(new android.animation.AnimatorListenerAdapter(){public void onAnimationEnd(android.animation.Animator a){settle=null;finishChoice();}});settle.start();
    }
    private void finishChoice(){if(day!=stored){stored=day;listener.commit(day,p);}}
    private void choose(boolean next){
        if(next==day){snap();return;}
        day=next;snap();
    }
    @Override public boolean performClick(){super.performClick();choose(!day);return true;}
    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info){
        super.onInitializeAccessibilityNodeInfo(info);info.setClassName("android.widget.Switch");
        info.setCheckable(true);info.setChecked(day);
    }
    @Override protected void onAttachedToWindow(){super.onAttachedToWindow();snap();}
    @Override protected void onDetachedFromWindow(){stop();pointer=-1;super.onDetachedFromWindow();}
    private void releaseFinger(){pointer=-1;setPressed(false);if(getParent()!=null)getParent().requestDisallowInterceptTouchEvent(false);}
    @Override public boolean onTouchEvent(MotionEvent e){
        int action=e.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN){
            stop();pointer=e.getPointerId(0);downX=e.getX();downY=e.getY();origin=p;dragging=false;setPressed(true);return true;
        }
        if(pointer==-1)return false;
        if(action==MotionEvent.ACTION_CANCEL){releaseFinger();snap();return true;}
        int i=e.findPointerIndex(pointer);if(i<0)return false;
        boolean up=action==MotionEvent.ACTION_UP||(action==MotionEvent.ACTION_POINTER_UP&&e.getActionIndex()==i);
        if(action!=MotionEvent.ACTION_MOVE&&!up)return true;
        float dx=e.getX(i)-downX,dy=e.getY(i)-downY;
        if(!dragging&&Math.abs(dy)>slop&&Math.abs(dy)>Math.abs(dx)){releaseFinger();snap();return true;}
        if(!dragging&&Math.abs(dx)>slop){dragging=true;getParent().requestDisallowInterceptTouchEvent(true);}
        if(dragging){progress(Math.max(0,Math.min(1,origin+dx/Math.max(1,TRAVEL*scale))));}
        if(up){releaseFinger();if(dragging)choose(p>=.5f);else performClick();}
        return true;
    }
}
