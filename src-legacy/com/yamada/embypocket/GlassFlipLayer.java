package com.yamada.embypocket;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;
import android.widget.FrameLayout;

/** One five-panel glass transition. Snapshot textures are shared, never copied per panel. */
final class GlassFlipLayer extends FrameLayout {
    private final Piece[] pieces=new Piece[GlassFlipGeometry.CARDS];
    private Bitmap front,back;
    private int pageWidth,pageHeight;
    GlassFlipLayer(Context context) {
        super(context);setClipChildren(false);setClipToPadding(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        for(int i=0;i<pieces.length;i++) { pieces[i]=new Piece(context);addView(pieces[i]); }
        setVisibility(INVISIBLE);
    }
    boolean begin(View outgoing,View incoming,int width,int height) {
        if(width<=0||height<=0)return false;
        try {
            float scale=Math.min(1f,960f/width);
            int bw=Math.max(1,Math.round(width*scale)),bh=Math.max(1,Math.round(height*scale));
            Bitmap a=Bitmap.createBitmap(bw,bh,Bitmap.Config.ARGB_8888);
            Bitmap b=Bitmap.createBitmap(bw,bh,Bitmap.Config.ARGB_8888);
            Canvas ac=new Canvas(a),bc=new Canvas(b);
            ac.scale(bw/(float)width,bh/(float)height);bc.scale(bw/(float)width,bh/(float)height);
            outgoing.draw(ac);incoming.draw(bc);
            front=a;back=b;pageWidth=width;pageHeight=height;
            for(Piece piece:pieces)piece.invalidate();
            setVisibility(VISIBLE);requestLayout();return true;
        } catch(RuntimeException|OutOfMemoryError error) { clear();return false; }
    }
    void progress(float progress,int direction,float duration,float stagger,float light) {
        for(int i=0;i<pieces.length;i++) {
            float phase=GlassFlipGeometry.phase(progress,i,direction,duration,stagger);
            Piece piece=pieces[i];
            float angle=GlassFlipGeometry.rotation(phase,direction);
            piece.phase=phase;piece.angle=angle;piece.light=light;
            piece.setCameraDistance(getResources().getDisplayMetrics().density*6500f);
            piece.setPivotX(piece.getWidth()*.5f);piece.setPivotY(piece.getHeight()*.5f);
            piece.setRotationY(angle);
            piece.setTranslationZ(Ui.dp(getContext(),2.2f*(float)Math.sin(Math.PI*phase)));
            piece.invalidate();
        }
    }
    void clear() {
        front=null;back=null;
        for(Piece piece:pieces) { piece.setRotationY(0f);piece.setTranslationZ(0f); }
        setVisibility(INVISIBLE);
    }
    @Override protected void onMeasure(int ws,int hs) {
        int width=MeasureSpec.getSize(ws),height=MeasureSpec.getSize(hs);setMeasuredDimension(width,height);
        for(int i=0;i<pieces.length;i++) {
            int left=Math.round(width*i/(float)pieces.length),right=Math.round(width*(i+1)/(float)pieces.length);
            pieces[i].measure(MeasureSpec.makeMeasureSpec(right-left,MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(height,MeasureSpec.EXACTLY));
        }
    }
    @Override protected void onLayout(boolean changed,int l,int t,int r,int b) {
        for(int i=0;i<pieces.length;i++) {
            int left=Math.round(getWidth()*i/(float)pieces.length),right=Math.round(getWidth()*(i+1)/(float)pieces.length);
            pieces[i].sliceLeft=left;pieces[i].layout(left,0,right,getHeight());
        }
    }
    private final class Piece extends View {
        final Paint texture=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
        final Paint glass=new Paint(Paint.ANTI_ALIAS_FLAG);
        final RectF imageRect=new RectF(),rect=new RectF();
        final android.graphics.Path round=new android.graphics.Path();
        float phase,angle,light;int sliceLeft;
        Piece(Context context) { super(context); }
        @Override protected void onDraw(Canvas canvas) {
            Bitmap image=phase<.5f?front:back;
            if(image==null)return;
            float turning=(float)Math.sin(Math.PI*phase);
            int save=canvas.save();
            round.reset();
            float radius=Ui.dp(getContext(),1.4f)*turning;
            round.addRoundRect(0f,0f,getWidth(),getHeight(),radius,radius,android.graphics.Path.Direction.CW);
            canvas.clipPath(round);
            imageRect.set(-sliceLeft,0,pageWidth-sliceLeft,pageHeight);
            canvas.drawBitmap(image,null,imageRect,texture);
            float energy=GlassFlipGeometry.reflectance(angle)*Math.max(0f,Math.min(1f,light));
            if(energy<=.001f||turning<=.001f) {canvas.restoreToCount(save);return;}
            float x=getWidth()*(.5f+.42f*(float)Math.sin(Math.toRadians(angle)));
            float span=Math.max(Ui.dp(getContext(),3),getWidth()*(.35f-.27f*Math.abs(angle)/90f));
            int bright=Math.round(255f*Math.min(.62f,energy*turning));
            glass.setShader(null);glass.setColor(0xFFFFFFFF);
            glass.setShader(new LinearGradient(x-span,0,x+span,getHeight()*.24f,
                    new int[]{0x00FFFFFF,(bright<<24)|0xFFFFFF,0x00FFFFFF},null,Shader.TileMode.CLAMP));
            rect.set(0,0,getWidth(),getHeight());canvas.drawRect(rect,glass);glass.setShader(null);
            glass.setStyle(Paint.Style.STROKE);
            glass.setStrokeWidth(Math.max(1f,Ui.dp(getContext(),.6f)));
            glass.setColor((Math.round(220f*turning*Math.max(.1f,energy))<<24)|0xFFFFFF);
            rect.inset(.5f,.5f);canvas.drawRoundRect(rect,radius,radius,glass);
            glass.setStyle(Paint.Style.FILL);
            canvas.restoreToCount(save);
        }
    }
}
