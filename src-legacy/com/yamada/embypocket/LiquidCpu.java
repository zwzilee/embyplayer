package com.yamada.embypocket;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Matrix;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.util.Log;

/** Same compatibility appearance, with bounded snapshot filtering outside draw. */
final class LiquidCpu implements Glass.Painter {
    private static final int MAX_FILTER_PIXELS=131072;
    private Bitmap image,softened;
    private BitmapShader sharpShader,softShader;
    private final Matrix imageMatrix=new Matrix();
    private int generation;
    private float sx,sy,padding;
    private int[] pixels,work;
    private final RectF destination=new RectF();
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
    private final Paint prefilter=new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint wash=new Paint(Paint.ANTI_ALIAS_FLAG),rim=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Geometry[] cache={new Geometry(),new Geometry(),new Geometry(),new Geometry()};
    private int slot;
    /** Frost: wide box diffusion instead of the light optical prefilter. */
    private boolean frost;
    /** The input already carries the diffusion; skip the extra box passes. */
    private boolean diffused;
    long snapshotFilters,filteredPixels,geometryBuilds,drawCalls;
    private static final class Geometry {
        final RectF bounds=new RectF(),inset=new RectF();final Path clip=new Path();
        float radius=-1,strength,insetRadius;LinearGradient shine,edge;
    }
    @Override public void snapshot(Bitmap bitmap,float scaleX,float scaleY,float margin){
        if(!(scaleX>0&&scaleY>0))throw new IllegalArgumentException("Invalid snapshot scale");
        int next=bitmap.getGenerationId();boolean changed=image!=bitmap||generation!=next;
        image=bitmap;generation=next;sx=scaleX;sy=scaleY;padding=margin;
        destination.set(-padding,-padding,image.getWidth()/sx-padding,image.getHeight()/sy-padding);
        if(changed)sharpShader=new BitmapShader(image,Shader.TileMode.CLAMP,Shader.TileMode.CLAMP);
        map(sharpShader,image);
        if(!changed&&softShader!=null)map(softShader,softened);
        if(!changed)return;
        softened=null;softShader=null;
        try{
            float scale=Math.min(.5f,(float)Math.sqrt(MAX_FILTER_PIXELS/((double)image.getWidth()*image.getHeight())));
            int w=Math.max(1,(int)(image.getWidth()*scale)),h=Math.max(1,(int)(image.getHeight()*scale)),count=w*h;
            Bitmap nextImage=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
            new Canvas(nextImage).drawBitmap(image,null,new RectF(0,0,w,h),prefilter);
            if(pixels==null||pixels.length<count){pixels=new int[count];work=new int[count];}
            nextImage.getPixels(pixels,0,w,0,0,w,h);
            if(frost&&!diffused){
                // Three box passes approximate a gaussian at this scale. The CPU path is the
                // fallback for pre-33 devices, so the footprint stays bounded: radius 5 on the
                // 0.5 downsample already covers ~10px of the live frame.
                for(int i=0;i<3;i++){box(pixels,work,w,h,5,true);box(work,pixels,w,h,5,false);}
            }else{
                box(pixels,work,w,h,1,true);box(work,pixels,w,h,1,false);
            }
            nextImage.setPixels(pixels,0,w,0,0,w,h);
            // Publish only after filtering. Never mutate/recycle a displayed input.
            softened=nextImage;
            softShader=new BitmapShader(softened,Shader.TileMode.CLAMP,Shader.TileMode.CLAMP);
            map(softShader,softened);snapshotFilters++;filteredPixels+=count;
        }catch(RuntimeException ex){softened=null;softShader=null;Log.w("PocketGlass","CPU prefilter unavailable; retaining last sharp transmission",ex);}
        catch(OutOfMemoryError ex){softened=null;softShader=null;Log.w("PocketGlass","CPU prefilter allocation deferred");}
    }
    private void map(BitmapShader shader,Bitmap bitmap){
        imageMatrix.setScale(destination.width()/bitmap.getWidth(),destination.height()/bitmap.getHeight());
        imageMatrix.postTranslate(destination.left,destination.top);
        shader.setLocalMatrix(imageMatrix);
    }
    private Geometry geometry(RectF bounds,float radius,float strength){
        for(Geometry g:cache)if(g.radius==radius&&g.strength==strength&&g.bounds.equals(bounds))return g;
        Geometry g=cache[slot++%cache.length];g.bounds.set(bounds);g.radius=radius;g.strength=strength;
        g.clip.reset();g.clip.addRoundRect(bounds,radius,radius,Path.Direction.CW);
        g.inset.set(bounds);g.inset.inset(.65f,.65f);
        g.insetRadius=Glass.roundedRadius(Math.max(0,radius-.65f),g.inset.width(),g.inset.height());
        g.shine=new LinearGradient(bounds.left,bounds.top,bounds.right,bounds.bottom,new int[]{0x12FFFFFF,0x00FFFFFF,0x05FFFFFF},null,Shader.TileMode.CLAMP);
        g.edge=new LinearGradient(bounds.left,bounds.top,bounds.right,bounds.bottom,new int[]{Color.argb(Math.round(160*strength),255,255,255),0x08FFFFFF,Color.argb(Math.round(85*strength),255,255,255)},null,Shader.TileMode.CLAMP);
        geometryBuilds++;return g;
    }
    @Override public void draw(Canvas canvas,RectF bounds,float radius,Theme theme,float pressure,float touchX,float touchY,boolean selection){
        if(image==null||bounds.isEmpty())return;
        radius=Glass.roundedRadius(radius,bounds.width(),bounds.height());
        Geometry g=geometry(bounds,radius,Glass.bounded(theme.glassRimStrength,0,1));
        int save=canvas.save();
        try{
        // Continuous blur mixture replaces whole-bitmap copy/blur on every press.
        int opacity=Math.round(255*Glass.bounded(theme.glassOpacity,0,1));
        // Frost cannot fall through to the soft layer when the prefilter failed: that
        // path has no soft shader and would paint a solid black rect.
        float blend=(frost&&softened!=null)?1f:(softened==null?0:Glass.bounded(theme.glassBlur,0,1));
        float a=opacity/255f,b=a*blend;
        // Two src-over passes must retain the configured total alpha, not darken
        // the surface: sharpAlpha*(1-softAlpha)+softAlpha == opacity.
        paint.setAlpha(b>=1f?0:Math.round(255f*(a-b)/(1f-b)));
        // Draw the sampled texture THROUGH an AA round-rect, never its padded
        // rectangular bitmap. Outside corners are untouched/transparent on software.
        paint.setShader(sharpShader);
        if(paint.getAlpha()>0)canvas.drawRoundRect(bounds,radius,radius,paint);
        if(b>0&&softShader!=null){paint.setShader(softShader);paint.setAlpha(Math.round(255f*b));canvas.drawRoundRect(bounds,radius,radius,paint);}
        if(frost){
            // Same milk the GPU shader mixes in, otherwise the fallback reads darker and
            // dirtier than the hardware path on the same theme.
            wash.setShader(null);wash.setColor(0xFFDBE3F0);wash.setAlpha(66);
            canvas.drawRoundRect(bounds,radius,radius,wash);
        }
        wash.setShader(null);wash.setColor(theme.glassTint);wash.setAlpha(Math.min(70,(theme.glassTint>>>24)+(selection?14:0)));canvas.drawRoundRect(bounds,radius,radius,wash);
        if(theme.glassSpecular&&!frost){wash.setAlpha(255);wash.setShader(g.shine);canvas.drawRoundRect(bounds,radius,radius,wash);wash.setShader(null);}
        if(theme.glassRim&&!g.inset.isEmpty()){rim.setStyle(Paint.Style.STROKE);rim.setStrokeWidth(1.25f);rim.setShader(g.edge);canvas.drawRoundRect(g.inset,g.insetRadius,g.insetRadius,rim);}
        }finally{paint.setShader(null);wash.setShader(null);canvas.restoreToCount(save);}
        drawCalls++;
    }
    @Override public void setDiffused(boolean on){
        if(diffused==on)return;
        diffused=on;
        generation=-1;   // the prefilter pass count changed; rebuild the texture
    }
    @Override public void setFrost(boolean on){
        if(frost==on)return;
        frost=on;
        // The prefiltered texture was built at the other radius; force a rebuild.
        generation=-1;
    }
    @Override public void release(){image=null;softened=null;sharpShader=null;softShader=null;paint.setShader(null);pixels=null;work=null;}
    static void blur(Bitmap bitmap, int radius, int passes) {
        if (bitmap == null || radius <= 0 || passes <= 0) return;
        int w = bitmap.getWidth(), h = bitmap.getHeight();
        if (w <= 1 || h <= 1) return;
        int r = Math.min(radius, Math.max(w, h));
        int[] pixels = new int[w * h], work = new int[w * h];
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h);
        for (int pass = 0; pass < Math.min(passes, 6); pass++) {
            box(pixels, work, w, h, r, true);
            box(work, pixels, w, h, r, false);
        }
        bitmap.setPixels(pixels, 0, w, 0, 0, w, h);
    }

    private static void box(int[] src, int[] dst, int width, int height, int radius, boolean horizontal) {
        int lines = horizontal ? height : width;
        int count = horizontal ? width : height;
        int stride = horizontal ? 1 : width;
        int span = radius * 2 + 1;
        for (int line = 0; line < lines; line++) {
            int origin = horizontal ? line * width : line;
            long a = 0, r = 0, g = 0, b = 0;
            for (int x = -radius; x <= radius; x++) {
                int c = src[origin + clamp(x, count) * stride];
                a += c >>> 24; r += (c >>> 16) & 255; g += (c >>> 8) & 255; b += c & 255;
            }
            for (int x = 0; x < count; x++) {
                dst[origin + x * stride] = ((int) (a / span) << 24) | ((int) (r / span) << 16)
                        | ((int) (g / span) << 8) | (int) (b / span);
                int add = src[origin + clamp(x + radius + 1, count) * stride];
                int sub = src[origin + clamp(x - radius, count) * stride];
                a += (add >>> 24) - (sub >>> 24);
                r += ((add >>> 16) & 255) - ((sub >>> 16) & 255);
                g += ((add >>> 8) & 255) - ((sub >>> 8) & 255);
                b += (add & 255) - (sub & 255);
            }
        }
    }
    private static int clamp(int index, int count) { return Math.max(0, Math.min(count - 1, index)); }
}
