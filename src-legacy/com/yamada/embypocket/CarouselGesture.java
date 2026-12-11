package com.yamada.embypocket;

/** Data-only gesture classifier shared with build-time checks. */
final class CarouselGesture {
    static final int PENDING=0, HORIZONTAL=1, VERTICAL=2, CANCELLED=3;
    private final float slop;
    private float startX,startY,dx,dy;
    private int axis=PENDING;
    CarouselGesture(float slop) { this.slop=Math.max(1f,slop); }
    void begin(float x,float y) { startX=x;startY=y;dx=dy=0f;axis=PENDING; }
    int move(float x,float y) {
        dx=x-startX;dy=y-startY;
        if(axis!=PENDING) return axis;
        float ax=Math.abs(dx),ay=Math.abs(dy);
        if(ax>slop&&ax>ay*1.2f) axis=HORIZONTAL;
        else if(ay>slop&&ay>=ax) axis=VERTICAL;
        return axis;
    }
    void cancel() { axis=CANCELLED; }
    int axis() { return axis; }
    float offset() { return dx; }
    /** +1 is next (left swipe), -1 previous, zero means settle back. */
    int finish(float width,float velocity,float minVelocity) {
        if(axis!=HORIZONTAL||width<=0f) return 0;
        if(Math.abs(dx)>=Math.max(slop*2.5f,width*.16f)) return dx<0f?1:-1;
        if(Math.abs(velocity)>=minVelocity&&dx*velocity>0f) return velocity<0f?1:-1;
        return 0;
    }
    static int wrap(int index,int count) { return count<=0?0:((index%count)+count)%count; }
}
