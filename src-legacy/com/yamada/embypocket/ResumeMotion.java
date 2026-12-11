package com.yamada.embypocket;

/** Quiet perspective for readable resume cards: no backside, fade-out or automatic paging. */
final class ResumeMotion {
    static final class Pose {
        final float scale,angle,alpha;
        Pose(float scale,float angle,float alpha) {this.scale=scale;this.angle=angle;this.alpha=alpha;}
    }
    static Pose pose(float distance,boolean enabled) {
        if(!enabled) return new Pose(1,0,1);
        float d=Math.max(-1,Math.min(1,distance)),amount=Math.abs(d);
        // Center stays face-on/full size; neighbours stand up in perspective.
        float eased=amount*amount*(3-2*amount);
        return new Pose(1-.24f*eased,-Math.signum(d)*64f*eased,1-.16f*amount);
    }
    static int destination(int scroll,int stride,int count,float velocity,int minVelocity) {
        if(stride<=0||count<=0) return 0;
        float position=scroll/(float)stride;
        int target=Math.round(position);
        if(Math.abs(velocity)>minVelocity) target=velocity>0?(int)Math.floor(position)+1:(int)Math.ceil(position)-1;
        return Math.max(0,Math.min(count-1,target));
    }
}
