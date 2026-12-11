package com.yamada.embypocket;

import android.animation.ValueAnimator;
import android.content.Context;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;
import java.util.ArrayList;
import java.util.List;

/** Touch-driven large library deck. Identity/click callbacks stay on the original card Views. */
final class LibraryDeck extends FrameLayout {
    private final List<View> cards=new ArrayList<>();
    private final CarouselGesture gesture;
    private final int minVelocity;
    private VelocityTracker velocity;
    private ValueAnimator animation;
    private float position,startPosition;
    private int selected;
    private int cardWidth,cardHeight;
    private float step,lift,tilt;
    private boolean dragging;
    private String dimensions="";

    LibraryDeck(Context context) {
        super(context);
        setClipChildren(false);setClipToPadding(false);setClickable(true);
        ViewConfiguration config=ViewConfiguration.get(context);
        gesture=new CarouselGesture(config.getScaledTouchSlop());
        minVelocity=config.getScaledMinimumFlingVelocity()*4;
        setFocusable(true);
    }
    void setCards(List<View> values) {
        cancel();
        for(View card:cards)removeView(card);
        cards.clear();
        if(values!=null)for(View card:values) {
            if(card.getParent() instanceof ViewGroup)((ViewGroup)card.getParent()).removeView(card);
            if(card instanceof HomeLibraryCard)((HomeLibraryCard)card).applyStyle();
            cards.add(card);addView(card,new FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT,LayoutParams.WRAP_CONTENT));
        }
        selected=Math.min(selected,Math.max(0,cards.size()-1));position=selected;
        applyStyle();update();requestLayout();
    }
    void applyStyle() {
        StyleTokens style=Theme.get().style;
        int width=Ui.dp(getContext(),style.libraryCardWidth);
        int height=Ui.dp(getContext(),style.libraryCardHeight);
        step=Ui.dp(getContext(),style.libraryStackOffset);
        lift=Ui.dp(getContext(),style.libraryStackLift);
        tilt=style.libraryStackTilt;
        String key=width+":"+height+":"+step+":"+lift+":"+tilt+":"+style.pagePadding;
        if(!dimensions.equals(key)) { dimensions=key;cardWidth=width;cardHeight=height;requestLayout(); }
        update();
    }
    @Override protected void onMeasure(int ws,int hs) {
        int width=MeasureSpec.getSize(ws);
        int horizontal=Ui.pagePad(getContext());
        int maxWidth=Math.max(Ui.dp(getContext(),100),width-horizontal*2-Math.round(step*2.8f));
        int measuredCardWidth=Math.min(cardWidth,maxWidth);
        int imageHeight=cardHeight;
        int measuredHeight=0;
        for(View card:cards) {
            if(card instanceof HomeLibraryCard)((HomeLibraryCard)card).applyStyle();
            card.measure(MeasureSpec.makeMeasureSpec(measuredCardWidth,MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(0,MeasureSpec.UNSPECIFIED));
            measuredHeight=Math.max(measuredHeight,card.getMeasuredHeight());
        }
        // Bottom reserve only needs room for the stacked cards' lift: the page
        // counter that used to live here is gone, so 24dp of dead air went too.
        int height=Math.max(imageHeight,measuredHeight)+Ui.dp(getContext(),8)+Math.round(lift*3f);
        setMeasuredDimension(width,resolveSize(height,hs));
    }
    @Override protected void onLayout(boolean changed,int l,int t,int r,int b) {
        int left=Ui.pagePad(getContext()),top=Ui.dp(getContext(),5);
        for(View card:cards)card.layout(left,top,left+card.getMeasuredWidth(),top+card.getMeasuredHeight());
        update();
    }
    private void update() {
        if(cards.isEmpty()) return;
        int base=Math.max(0,Math.min(cards.size()-1,(int)Math.floor(position)));
        // Draw the rear cards first. Their partly visible edges stay behind the front card.
        for(int i=0;i<cards.size();i++) {
            View card=cards.get(i);
            float slot=i-position;
            boolean visible=slot>=-1.2f&&slot<4.2f;
            if(card.getVisibility()!=(visible?VISIBLE:INVISIBLE))card.setVisibility(visible?VISIBLE:INVISIBLE);
            if(!visible)continue;
            float w=Math.max(1,card.getMeasuredWidth());
            CardDeckGeometry.Pose pose=CardDeckGeometry.pose(slot,w,step,lift,tilt);
            boolean enabled=Theme.get().style.animations;
            /*
             * Full deck perspective: rotationY + cameraDistance + a per-card translationZ. The
             * stack only reads as a stack because the rear cards sit at a different depth; the
             * flat variant was tried and it looked like paper cut-outs, so it is gone.
             */
            card.setPivotX(0f);card.setPivotY(cardHeight*.5f);
            card.setTranslationX(pose.x);card.setTranslationY(enabled?pose.y:0f);
            card.setScaleX(pose.scale);card.setScaleY(pose.scale);
            card.setRotationY(enabled?pose.angle:0f);
            card.setCameraDistance(getResources().getDisplayMetrics().density*9000f);
            card.setAlpha(pose.alpha);
            if(card instanceof HomeLibraryCard)((HomeLibraryCard)card).focus(slot);
            card.setTranslationZ(Ui.dp(getContext(),pose.depth));
            card.setImportantForAccessibility(Math.abs(slot)<.15f?IMPORTANT_FOR_ACCESSIBILITY_AUTO:IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        }
        int current=Math.max(0,Math.min(cards.size()-1,Math.round(position)));
        setContentDescription("媒体库卡片，第 "+(current+1)+" 项，共 "+cards.size()+" 项");
    }
    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        int action=event.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN) {
            cancel();startPosition=position;gesture.begin(event.getX(),event.getY());dragging=false;
            releaseVelocity();velocity=VelocityTracker.obtain();
        }
        if(velocity!=null)velocity.addMovement(event);
        if(action==MotionEvent.ACTION_DOWN&&getParent()!=null)getParent().requestDisallowInterceptTouchEvent(true);
        if(action==MotionEvent.ACTION_MOVE&&getParent()!=null) {
            int axis=gesture.move(event.getX(),event.getY());
            getParent().requestDisallowInterceptTouchEvent(axis!=CarouselGesture.VERTICAL);
        }
        if(action==MotionEvent.ACTION_UP)gesture.move(event.getX(),event.getY());
        if(action==MotionEvent.ACTION_POINTER_DOWN)gesture.cancel();
        boolean handled=super.dispatchTouchEvent(event);
        if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL) {
            if(getParent()!=null)getParent().requestDisallowInterceptTouchEvent(false);
            releaseVelocity();
        }
        return handled;
    }
    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        if(event.getActionMasked()==MotionEvent.ACTION_MOVE&&cards.size()>1
                &&gesture.move(event.getX(),event.getY())==CarouselGesture.HORIZONTAL) {
            dragging=true;if(getParent()!=null)getParent().requestDisallowInterceptTouchEvent(true);
            return true;
        }
        return false;
    }
    @Override public boolean onTouchEvent(MotionEvent event) {
        switch(event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:return true;
            case MotionEvent.ACTION_MOVE:
                if(gesture.move(event.getX(),event.getY())==CarouselGesture.HORIZONTAL&&cards.size()>1) {
                    dragging=true;
                    if(getParent()!=null)getParent().requestDisallowInterceptTouchEvent(true);
                    float width=Math.max(1f,Math.min(cardWidth,getWidth()-Ui.pagePad(getContext())*2));
                    position=CardDeckGeometry.clampPosition(startPosition-gesture.offset()/width,cards.size());
                    update();
                }
                return true;
            case MotionEvent.ACTION_UP:
                if(dragging) {
                    float vx=0f;if(velocity!=null){velocity.computeCurrentVelocity(1000);vx=velocity.getXVelocity();}
                    int direction=gesture.finish(cardWidth,vx,minVelocity);
                    int target=Math.round(position);
                    if(direction!=0&&target==Math.round(startPosition))target+=direction;
                    snap(Math.max(0,Math.min(cards.size()-1,target)));
                } else performClick();
                return true;
            case MotionEvent.ACTION_CANCEL:
                gesture.cancel();if(dragging)snap(selected);return true;
            default:return true;
        }
    }
    @Override public boolean performClick() { super.performClick();return true; }
    /** Called by card wrappers: a rear-card tap raises it, a front-card tap opens its library. */
    void cardClicked(int index,Runnable open) {
        if(dragging||gesture.axis()!=CarouselGesture.PENDING)return;
        if(index!=Math.round(position)||Math.abs(position-index)>.12f)snap(index);
        else {selected=index;open.run();}
    }
    private void snap(final int destination) {
        cancel();selected=destination;
        if(!Theme.get().style.animations){position=selected;dragging=false;update();return;}
        final ValueAnimator value=ValueAnimator.ofFloat(position,selected);animation=value;
        value.setDuration(Math.round(390f/Math.max(.5f,Math.min(2f,Theme.get().style.animationSpeed))));
        value.setInterpolator(new OvershootInterpolator(.55f));
        value.addUpdateListener(a -> {position=(Float)a.getAnimatedValue();update();});
        value.addListener(new android.animation.AnimatorListenerAdapter(){
            @Override public void onAnimationEnd(android.animation.Animator a){
                if(animation!=value)return;animation=null;position=selected;dragging=false;update();
            }
        });value.start();
    }
    private void cancel(){if(animation!=null){ValueAnimator value=animation;animation=null;value.cancel();}}
    private void releaseVelocity(){if(velocity!=null){velocity.recycle();velocity=null;}}
    @Override protected void onDetachedFromWindow(){cancel();releaseVelocity();super.onDetachedFromWindow();}
}
