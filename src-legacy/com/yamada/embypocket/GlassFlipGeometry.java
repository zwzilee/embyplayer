package com.yamada.embypocket;

/** Five independent flip phases, with reversible ordering and bounded optical response. */
final class GlassFlipGeometry {
    static final int CARDS=5;
    private GlassFlipGeometry() {}
    static float phase(float progress,int card,int direction,float duration,float stagger) {
        float base=Math.max(1f,duration), delay=Math.max(0f,Math.min(stagger,base*.20f));
        int order=direction>=0?card:CARDS-1-card;
        float local=(clamp(progress)*(base+(CARDS-1)*delay)-order*delay)/base;
        local=clamp(local);
        return local*local*(3f-2f*local);
    }
    static float rotation(float phase,int direction) {
        float p=clamp(phase);
        float angle=p<.5f?-180f*p:180f*(1f-p);
        return Math.max(-89.6f,Math.min(89.6f,angle))*(direction>=0?1f:-1f);
    }
    static float reflectance(float angle) {
        float cos=(float)Math.abs(Math.cos(Math.toRadians(angle)));
        return .025f+.48f*(1f-cos)*(1f-cos);
    }
    static float clamp(float p) {
        if(Float.isNaN(p)||Float.isInfinite(p))return 0f;
        return Math.max(0f,Math.min(1f,p));
    }
}
