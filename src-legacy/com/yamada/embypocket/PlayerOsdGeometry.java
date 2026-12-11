package com.yamada.embypocket;

/** Reference screenshot anchors. Pure pixel geometry, independent of Android/theme/density. */
final class PlayerOsdGeometry {
    static final int TOP=0, CAPTION=1, SEEK=2, TRANSPORT=3, OPTIONS=4, LEFT=5, SPEED=6, UNLOCK=7;
    static final class Box {
        final int x,y,w,h;
        Box(int x,int y,int w,int h) { this.x=x;this.y=y;this.w=Math.max(1,w);this.h=Math.max(1,h); }
    }
    static float scale(int w,int h) { return Math.max(.1f,Math.min(w/864f,h/393f)); }
    static Box box(int kind,int w,int h,int safeLeft,int safeTop,int safeRight,int safeBottom) {
        int left=Math.max(safeLeft,Math.round(w*.055f)), right=Math.max(safeRight,Math.round(w*.055f));
        int usable=Math.max(1,w-left-right);
        boolean wide=w>=h;
        float s=scale(w,h);
        // 十英尺外「图标 + 文字」要一起塞进一行：大屏给 56 个基准单位，手机维持 44。
        int button=Math.round((w>=1280?56:44)*s);
        int bottom=Math.min(h-safeBottom,Math.round(h*.957f));
        int rowY=bottom-button;
        int captionY=wide?Math.round(h*.683f):rowY-Math.round(82*s);
        int seekY=wide?Math.round(h*.779f):rowY-Math.round(43*s);
        int top=Math.max(safeTop,Math.round(8*s));
        switch(kind) {
            case TOP: return new Box(left,top,usable,Math.round(48*s));
            case CAPTION: return new Box(left,captionY,usable,Math.round(28*s));
            case SEEK: return new Box(left,seekY,usable,Math.round(32*s));
            case TRANSPORT: return new Box(left,rowY,Math.round(usable*(wide?.177f:.43f)),button);
            case OPTIONS: {
                int width=Math.round(usable*(wide?.259f:.51f));
                return new Box(w-right-width,rowY,width,button);
            }
            case LEFT: return new Box(left-Math.round(6*s),Math.round(h*.387f),Math.round(44*s),Math.round(h*(wide?.23f:.16f)));
            case UNLOCK: return new Box(left-Math.round(6*s),Math.round(h*.5f)-button/2,button,button);
            case SPEED: {
                int width=Math.round((wide?56:44)*s);
                int height=Math.round((wide?56:128)*s);
                return new Box(w-right-width,Math.round(h*.5f)-height/2,width,height);
            }
            default: return new Box(0,0,1,1);
        }
    }
}
