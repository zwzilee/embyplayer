package com.yamada.embypocket;

import android.graphics.*;
import android.view.View;

/** Two bounded optical layers: wallpaper and transparent tab ink. API 33+. */
final class NavBubbleOptics {
    static final String AGSL =
            "uniform shader content; uniform float2 center; uniform float2 radius; uniform float bend; uniform float inkPass;"
            + "half4 main(float2 p) { float2 q=(p-center)/radius; float r=length(q);"
            + "float edge=smoothstep(0.16,0.93,r) * (1.0-smoothstep(0.93,1.0,r));"
            + "float2 n=q/max(r,0.08); half4 c=content.eval(p+n*(bend*edge));"
            + "return half4(c.rgb*half(mix(0.85,1.0,inkPass)),c.a); }";
    private final Layer wallpaperLayer=new Layer("NavWaterWallpaper",0), inkLayer=new Layer("NavWaterInk",1);
    private final int[] sourceLocation=new int[2], stripLocation=new int[2];
    private WallpaperView source;
    private long revision=Long.MIN_VALUE;
    private int lastX,lastY,lastW,lastH;
    private static final class Layer {
        final RuntimeShader shader=new RuntimeShader(AGSL);
        final RenderNode node;
        float x=Float.NaN,y,rx,ry,bend;
        Layer(String name,float pass){node=new RenderNode(name);shader.setFloatUniform("inkPass",pass);}
        void update(float x,float y,float rx,float ry,float bend){
            if(x==this.x&&y==this.y&&rx==this.rx&&ry==this.ry&&bend==this.bend)return;
            shader.setFloatUniform("center",x,y);shader.setFloatUniform("radius",Math.max(1,rx),Math.max(1,ry));
            shader.setFloatUniform("bend",bend);
            node.setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader,"content"));
            this.x=x;this.y=y;this.rx=rx;this.ry=ry;this.bend=bend;
        }
        void replay(Canvas canvas,Path mask,int pad){
            int save=canvas.save();
            try{canvas.clipPath(mask);canvas.translate(-pad,-pad);canvas.drawRenderNode(node);}
            finally{canvas.restoreToCount(save);}
        }
    }
    private static int padding(float dp){return Math.max(1,Math.round(16*dp));}
    void draw(Canvas canvas, View strip, WallpaperView wallpaper, Path mask,
              float cx,float cy,float rx,float ry,float bend,float dp){
        if(wallpaper==null)return;
        int pad=padding(dp),w=strip.getWidth()+pad*2,h=strip.getHeight()+pad*2;
        strip.getLocationInWindow(stripLocation);wallpaper.getLocationInWindow(sourceLocation);
        int x=sourceLocation[0]-stripLocation[0]+pad, y=sourceLocation[1]-stripLocation[1]+pad;
        long rev=wallpaper.visualRevision();
        RenderNode node=wallpaperLayer.node;
        if(source!=wallpaper||revision!=rev||x!=lastX||y!=lastY||w!=lastW||h!=lastH||!node.hasDisplayList()){
            node.setPosition(0,0,w,h);
            RecordingCanvas c=node.beginRecording(w,h);
            try{c.translate(x,y);wallpaper.draw(c);}finally{node.endRecording();}
            source=wallpaper;revision=rev;lastX=x;lastY=y;lastW=w;lastH=h;
        }
        wallpaperLayer.update(cx+pad,cy+pad,rx,ry,bend);
        wallpaperLayer.replay(canvas,mask,pad);
    }
    void drawInk(Canvas canvas,View strip,Path mask,float cx,float cy,float rx,float ry,float bend,float dp,NavBubbleStrip.Ink children){
        int pad=padding(dp),w=strip.getWidth()+pad*2,h=strip.getHeight()+pad*2;
        RenderNode node=inkLayer.node;
        node.setPosition(0,0,w,h);
        RecordingCanvas c=node.beginRecording(w,h);
        try{c.translate(pad,pad);children.draw(c);}finally{node.endRecording();}
        inkLayer.update(cx+pad,cy+pad,rx,ry,bend);
        int save=canvas.save();
        try{canvas.clipOutPath(mask);children.draw(canvas);}finally{canvas.restoreToCount(save);}
        inkLayer.replay(canvas,mask,pad);
    }
}
