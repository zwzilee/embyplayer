package com.yamada.embypocket;

import android.content.Context;
import android.animation.ValueAnimator;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.DecelerateInterpolator;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.FrameLayout;
import java.util.ArrayList;
import java.util.List;

/** Finger-driven resume rail: subtle depth, one-card snap, never auto-plays or auto-pages. */
final class ResumeRail extends HorizontalScrollView {
    private final LinearLayout strip;
    private final List<View> cards=new ArrayList<>();
    private final CarouselGesture gesture;
    private ValueAnimator animator;
    private int cardWidth,stride,targetScroll;
    private boolean touched,flinging;
    private final Runnable settle=() -> snap(ResumeMotion.destination(getScrollX(),stride,cards.size(),0,0));
    ResumeRail(Context c) {
        super(c);
        setHorizontalScrollBarEnabled(false);setClipChildren(false);setClipToPadding(false);
        gesture=new CarouselGesture(ViewConfiguration.get(c).getScaledTouchSlop());
        strip=new LinearLayout(c);strip.setOrientation(LinearLayout.HORIZONTAL);
        strip.setClipChildren(false);strip.setClipToPadding(false);
        addView(strip,new FrameLayout.LayoutParams(-2,-2));
    }
    void setCards(List<View> entries,int width) {
        cards.clear();strip.removeAllViews();cardWidth=width;
        stride=Math.round(width*.68f);
        int gutter=Math.max(0,(getResources().getDisplayMetrics().widthPixels-width)/2);
        strip.setPadding(gutter,Ui.dp(getContext(),12),gutter,Ui.dp(getContext(),12));
        for(View card:entries) {
            cards.add(card);
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(width,-2);
            lp.rightMargin=stride-width;strip.addView(card,lp);
        }
        requestLayout();post(this::depth);
    }
    @Override protected void onSizeChanged(int w,int h,int ow,int oh) {
        super.onSizeChanged(w,h,ow,oh);
        int gutter=Math.max(0,(w-cardWidth)/2);
        // First and last cover can both reach the exact center.
        strip.setPadding(gutter,Ui.dp(getContext(),12),gutter+cardWidth-stride,Ui.dp(getContext(),12));
    }
    @Override protected void onScrollChanged(int x,int y,int ox,int oy) {
        super.onScrollChanged(x,y,ox,oy);depth();
        // Motion is driven by our snap animator, not a second delayed snap.
    }
    /**
     * Per-card perspective pose.
     *
     * Full motion: cameraDistance is set unconditionally, the card turns on Y by its distance
     * from the centre, and every card gets its own translationZ, which is what makes the rail
     * read as a curved shelf instead of a flat strip.
     *
     * Values are still compared before they are written: setting a transform property
     * invalidates the view, and depth() runs on every pixel of scroll.
     */
    private void depth() {
        final boolean animated=Theme.get().style.animations;
        final float density=getResources().getDisplayMetrics().density;
        final int scrollX=getScrollX();
        for(int i=0;i<cards.size();i++) {
            View card=cards.get(i);
            float distance=(i*stride-scrollX)/(float)Math.max(1,stride);
            ResumeMotion.Pose pose=ResumeMotion.pose(distance,animated);
            if(card.getPivotX()!=card.getWidth()/2f||card.getPivotY()!=card.getHeight()/2f) {
                card.setPivotX(card.getWidth()/2f);card.setPivotY(card.getHeight()/2f);
            }
            card.setCameraDistance(density*1800);
            if(card.getRotationY()!=pose.angle) card.setRotationY(pose.angle);
            float z=Ui.dp(getContext(),12f*(1f-Math.min(1,Math.abs(distance))));
            if(card.getTranslationZ()!=z) card.setTranslationZ(z);
            if(card.getScaleX()!=pose.scale){card.setScaleX(pose.scale);card.setScaleY(pose.scale);}
            if(card.getAlpha()!=pose.alpha) card.setAlpha(pose.alpha);
        }
    }
    @Override public boolean dispatchTouchEvent(MotionEvent e) {
        int action=e.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN) {
            cancelSnap();flinging=false;touched=true;
            removeCallbacks(settle);gesture.begin(e.getX(),e.getY());
            if(getParent()!=null) getParent().requestDisallowInterceptTouchEvent(true);
        } else if(action==MotionEvent.ACTION_MOVE) {
            int axis=gesture.move(e.getX(),e.getY());
            if(getParent()!=null) getParent().requestDisallowInterceptTouchEvent(axis!=CarouselGesture.VERTICAL);
        } else if(action==MotionEvent.ACTION_POINTER_DOWN) gesture.cancel();
        if(action==MotionEvent.ACTION_UP) gesture.move(e.getX(),e.getY());
        boolean handled=super.dispatchTouchEvent(e);
        if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL) {
            touched=false;
            if(getParent()!=null) getParent().requestDisallowInterceptTouchEvent(false);
            if(gesture.axis()==CarouselGesture.HORIZONTAL&&!flinging) post(settle);
        }
        return handled;
    }
    @Override public void fling(int velocityX) {
        flinging=true;
        int min=ViewConfiguration.get(getContext()).getScaledMinimumFlingVelocity()*3;
        snap(ResumeMotion.destination(getScrollX(),stride,cards.size(),velocityX,min));
        flinging=true; // ACTION_UP must not overwrite the velocity-derived target.
    }
    boolean canActivate() {return gesture.axis()==CarouselGesture.PENDING;}
    void cardClicked(View card,Runnable play) {
        if(!canActivate()) return;
        int index=cards.indexOf(card);
        if(index<0) return;
        if(Math.abs(getScrollX()-index*stride)>Math.max(2,stride*.06f)) snap(index);
        else play.run();
    }
    private void snap(int index) {
        cancelSnap();flinging=false;removeCallbacks(settle);
        targetScroll=index*stride;
        if(!Theme.get().style.animations) {scrollTo(targetScroll,0);return;}
        animator=ValueAnimator.ofInt(getScrollX(),targetScroll);
        animator.setDuration(Math.round(280/Math.max(.5f,Theme.get().style.animationSpeed)));
        animator.setInterpolator(new DecelerateInterpolator(1.4f));
        animator.addUpdateListener(a -> scrollTo((Integer)a.getAnimatedValue(),0));
        animator.start();
    }
    private void cancelSnap() {if(animator!=null) {animator.cancel();animator=null;}}
    @Override protected void onDetachedFromWindow() {cancelSnap();removeCallbacks(settle);super.onDetachedFromWindow();}
}
