package com.yamada.embypocket;

/** Pixel geometry for the calm detail page; independent of Android/density for tests. */
final class DetailLayout {
    private DetailLayout(){}
    static int bodyWidth(int width){return Math.max(1,Math.round(Math.max(1,width)*.88f));}
    static int heroHeight(int width,int height,int insetTop){
        int w=Math.max(1,width),h=Math.max(1,height);
        int top=Math.max(0,Math.min(insetTop,h/8));
        float wanted=w>h?h*.56f:w*1.04f+top;
        return Math.max(1,Math.min(Math.round(h*.62f),Math.round(wanted)));
    }
    static int logoWidth(int width){return Math.max(1,Math.round(Math.max(1,width)*.68f));}
    static int logoHeight(int width,int height){return Math.max(1,Math.min(Math.round(Math.max(1,width)*.20f),Math.round(Math.max(1,height)*.16f)));}
    static float scrimAlpha(float y){
        if(Float.isNaN(y))return 0f;
        float at=Math.max(0f,Math.min(1f,y));
        float start=.35f,t=(at-start)/(1f-start);
        if(t<=0)return 0f;
        return t*t*(3f-2f*t);
    }
}
