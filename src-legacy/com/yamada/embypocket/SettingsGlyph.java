package com.yamada.embypocket;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

/** Small scale-independent vector artwork: no emoji, icon fonts, or raster assets. */
public final class SettingsGlyph extends View {
    private final String key;
    private final int color;
    private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path=new Path();
    public SettingsGlyph(Context context,String key,int color) {
        super(context); this.key=key; this.color=color; setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }
    private void line(Canvas c,float x,float y,float xx,float yy) { c.drawLine(x,y,xx,yy,p); }
    private void box(Canvas c,float l,float t,float r,float b,float radius) { c.drawRoundRect(new RectF(l,t,r,b),radius,radius,p); }
    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float size=Math.min(getWidth(),getHeight());
        canvas.save(); canvas.translate((getWidth()-size)/2f,(getHeight()-size)/2f); canvas.scale(size/30f,size/30f);
        p.setStyle(Paint.Style.FILL); p.setColor(color); canvas.drawCircle(15,15,15,p);
        p.setStyle(Paint.Style.STROKE); p.setColor(0xffffffff); p.setStrokeWidth(1.55f);
        p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeJoin(Paint.Join.ROUND);
        switch(key) {
            case "typography":
                path.reset();path.moveTo(7,22);path.lineTo(12,8);path.lineTo(17,22);canvas.drawPath(path,p);line(canvas,9,17,15,17);
                canvas.drawOval(new RectF(19,14,24,21),p);line(canvas,24,14,24,22);break;
            case "background":
                box(canvas,6,7,24,23,2);canvas.drawCircle(11,12,1.8f,p);path.reset();path.moveTo(7,22);path.lineTo(13,16);path.lineTo(17,20);path.lineTo(21,14);path.lineTo(24,18);canvas.drawPath(path,p);break;
            case "material":
                path.reset();path.moveTo(15,5);path.lineTo(24,15);path.lineTo(15,25);path.lineTo(6,15);path.close();canvas.drawPath(path,p);line(canvas,6,15,24,15);line(canvas,15,5,11,15);line(canvas,11,15,15,25);break;
            case "motion":
                path.reset();path.moveTo(17,6);path.lineTo(9,16);path.lineTo(15,16);path.lineTo(12,24);path.lineTo(22,12);path.lineTo(16,12);path.close();canvas.drawPath(path,p);break;
            case "theme":
                path.reset(); path.moveTo(8,9); path.cubicTo(12,5,21,7,23,12); path.cubicTo(26,19,18,22,17,18);
                path.cubicTo(16,16,13,18,10,18); path.cubicTo(6,18,5,12,8,9); canvas.drawPath(path,p);
                p.setStyle(Paint.Style.FILL); canvas.drawCircle(11,11,1,p); canvas.drawCircle(16,10,1,p); canvas.drawCircle(20,13,1,p); break;
            case "subtitle":
                box(canvas,6,8,24,22,2); line(canvas,9,13,13,13); line(canvas,17,13,21,13); line(canvas,9,18,21,18); break;
            case "audio":
                path.reset(); path.moveTo(7,12); path.lineTo(11,12); path.lineTo(16,8); path.lineTo(16,22); path.lineTo(11,18); path.lineTo(7,18); path.close(); canvas.drawPath(path,p);
                canvas.drawArc(new RectF(14,9,25,21),-60,120,false,p); break;
            case "playback":
                canvas.drawCircle(15,15,9,p); path.reset(); path.moveTo(13,10); path.lineTo(20,15); path.lineTo(13,20); path.close(); canvas.drawPath(path,p); break;
            case "danmaku":
                path.reset();path.moveTo(8,7);path.lineTo(23,7);path.lineTo(23,19);path.lineTo(15,19);path.lineTo(10,23);path.lineTo(10,19);path.lineTo(7,19);path.lineTo(7,8);path.close();canvas.drawPath(path,p);
                line(canvas,10,11,20,11);line(canvas,10,15,16,15);break;
            case "watched":
                path.reset();path.moveTo(9,15.5f);path.lineTo(13,19.5f);path.lineTo(21,10.5f);canvas.drawPath(path,p);break;
            case "player":
                path.reset();path.moveTo(12,8);path.lineTo(23,15);path.lineTo(12,22);path.close();canvas.drawPath(path,p);break;
            case "exo":
                box(canvas,6,7,24,23,3);path.reset();path.moveTo(12,11);path.lineTo(20,15);path.lineTo(12,19);path.close();canvas.drawPath(path,p);break;
            case "mpv":
                box(canvas,6,8,24,21,2);line(canvas,15,21,15,24);line(canvas,11,24,19,24);
                path.reset();path.moveTo(12,11);path.lineTo(19,14.5f);path.lineTo(12,18);path.close();canvas.drawPath(path,p);break;
            default: break;
        }
        canvas.restore();
    }
}
