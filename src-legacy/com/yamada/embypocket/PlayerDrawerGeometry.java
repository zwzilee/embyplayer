package com.yamada.embypocket;

/** Pure geometry for the player-only drawer; no player layout or aspect policy. */
final class PlayerDrawerGeometry {
    private PlayerDrawerGeometry() {}

    static final class Box {
        final int x, y, width, height;
        Box(int x, int y, int width, int height) {
            this.x=x; this.y=y; this.width=width; this.height=height;
        }
    }

    static Box box(int width, int height, float density,
                   int left, int top, int right, int bottom) {
        density=Math.max(.1f,density);
        left=Math.max(0,Math.min(left,Math.max(0,width-1)));
        right=Math.max(0,Math.min(right,Math.max(0,width-left-1)));
        top=Math.max(0,Math.min(top,Math.max(0,height-1)));
        bottom=Math.max(0,Math.min(bottom,Math.max(0,height-top-1)));
        int availableW=Math.max(1,width-left-right);
        int availableH=Math.max(1,height-top-bottom);
        int gap=Math.min(Math.round(12*density),Math.min(availableW,availableH)/8);
        boolean landscape=width>=height;
        int desired=Math.round(availableW*(landscape?.40f:.88f));
        if(landscape) desired=Math.min(desired,Math.round(420*density));
        int drawerW=Math.max(1,Math.min(desired,availableW-2*gap));
        return new Box(width-right-gap-drawerW,top+gap,drawerW,
                Math.max(1,availableH-2*gap));
    }

    /** Restrained perspective; offscreen cards are reset by the caller. */
    static float normalized(float center, float viewportHeight) {
        if(viewportHeight<=0) return 0;
        return Math.max(-1f,Math.min(1f,(center-viewportHeight*.5f)/(viewportHeight*.5f)));
    }
    static float rotation(float normalized) { return -12f*clamp(normalized); }
    static float scale(float normalized) { return 1f-.05f*Math.abs(clamp(normalized)); }
    static float alpha(float normalized) { return 1f-.35f*Math.abs(clamp(normalized)); }
    private static float clamp(float n) { return Math.max(-1f,Math.min(1f,n)); }
}
