package com.yamada.embypocket;

/** Bounded geometry for a top-anchored, downward-expanding liquid-glass switcher. */
final class ServerSwitcherGeometry {
    private ServerSwitcherGeometry(){}
    static final class Box {
        final int left,top,width,height;
        Box(int l,int t,int w,int h){left=l;top=t;width=w;height=h;}
    }
    static Box bounds(int screenWidth,int screenHeight,int safeTop,int safeBottom,int nameWidth,int count,boolean expanded,int density100){
        int sw=Math.max(1,screenWidth),sh=Math.max(1,screenHeight);
        float d=Math.max(.5f,Math.min(5f,density100/100f));
        int margin=Math.min(Math.round(18*d),Math.max(0,(sw-1)/2));
        int top=(int)Math.min((long)Math.max(0,safeTop)+Math.round(12*d),Math.max(0,sh-1));
        int roomW=Math.max(1,sw-2*margin),roomH=(int)Math.max(1L,(long)sh-top-Math.max(0,safeBottom)-Math.round(16*d));
        int width=expanded?Math.round(286*d):Math.max(Math.round(96*d),(int)Math.min(Math.round(230*d),(long)Math.max(0,nameWidth)+Math.round(58*d)));
        int rows=Math.max(1,Math.min(5,count));
        int height=expanded?Math.round((44+rows*48+12)*d):Math.round(44*d);
        return new Box(margin,top,Math.min(roomW,width),Math.min(roomH,height));
    }
    static float progress(float value){if(Float.isNaN(value))return 0f;return Math.max(0,Math.min(1,value));}
    static int mix(int from,int to,float value){double p=progress(value);return (int)Math.round(from+(to-(double)from)*p);}
}
