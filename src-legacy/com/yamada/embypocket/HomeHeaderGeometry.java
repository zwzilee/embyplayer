package com.yamada.embypocket;

/** Shared top clearance for home content when there is no hero behind the switcher. */
final class HomeHeaderGeometry {
    private HomeHeaderGeometry(){}
    static int clearance(int width,int height,int safeTop,int safeBottom,int density100){
        ServerSwitcherGeometry.Box pill=ServerSwitcherGeometry.bounds(width,height,safeTop,safeBottom,0,0,false,density100);
        float density=Math.max(.5f,Math.min(5f,density100/100f));
        return (int)Math.min(Math.max(1,height),(long)pill.top+pill.height+Math.round(20*density));
    }
}
