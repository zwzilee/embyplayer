package com.yamada.embypocket;

import android.content.Context;
import android.view.*;
import android.widget.*;
import org.json.JSONObject;
import java.util.*;

final class WatchViews {
    static TextView text(Context c,String s,float size,int color) { TextView t=new TextView(c); t.setText(s); t.setTextSize(size); t.setTextColor(color); t.setIncludeFontPadding(false); UiStyle.protect(t); return t; }
    static LinearLayout section(Context c,String title,String detail){LinearLayout box=new LinearLayout(c);box.setGravity(Gravity.CENTER_VERTICAL);box.setPadding(0,Ui.dp(c,6),0,Ui.dp(c,3));TextView name=text(c,title,18,Ui.TEXT);name.setTypeface(null,1);box.addView(name,new LinearLayout.LayoutParams(0,-2,1));if(!detail.isEmpty()){TextView badge=text(c,detail,11,Theme.get().accentText);badge.setPadding(Ui.dp(c,9),Ui.dp(c,4),Ui.dp(c,9),Ui.dp(c,4));badge.setBackground(Ui.round(Ui.alpha(Ui.ACCENT,.15f),Ui.dp(c,12)));box.addView(badge);}return box;}
    static void empty(LinearLayout parent,String title,String hint){Context c=parent.getContext();LinearLayout box=column(c);box.setPadding(Ui.dp(c,16),Ui.dp(c,14),Ui.dp(c,16),Ui.dp(c,14));box.setBackground(Ui.round(Ui.CARD,Ui.dp(c,14)));box.addView(text(c,title,15,Ui.TEXT));TextView sub=text(c,hint,12,Ui.TEXT_DIM);sub.setPadding(0,Ui.dp(c,5),0,0);box.addView(sub);add(parent,box);}
    static LinearLayout column(Context c) { LinearLayout l=new LinearLayout(c); l.setOrientation(1); return l; }
    static View wallpaper(View v) { if(v instanceof WallpaperView)return v; if(v instanceof ViewGroup) { ViewGroup g=(ViewGroup)v; for(int i=0;i<g.getChildCount();i++) { View found=wallpaper(g.getChildAt(i)); if(found!=null)return found; } } return null; }
    static Glass.Panel panel(Context c) {
        Glass.Panel p=new Glass.Panel(c); p.applyTheme(Theme.get()); p.setSurfaceRadius(18); p.setClearDensity(.27f); UiStyle.protect(p);
        p.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            public void onViewAttachedToWindow(View v) { p.setBackdrop(wallpaper(p.getRootView())); }
            public void onViewDetachedFromWindow(View v) { p.setBackdrop(null); }
        }); return p;
    }
    static void style(View v) { if(v instanceof Glass.Panel)((Glass.Panel)v).applyTheme(Theme.get()); if(v instanceof ViewGroup) { ViewGroup g=(ViewGroup)v; for(int i=0;i<g.getChildCount();i++)style(g.getChildAt(i)); } }
    static void add(LinearLayout body,View view) { LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2); lp.topMargin=Ui.dp(body.getContext(),10); body.addView(view,lp); }
    static View card(Context c,Server server,JSONObject item,String title,String subtitle,String source,float progress,Runnable click,View.OnLongClickListener hold) {
        return card(c,null,server,item,title,subtitle,source,progress,click,hold);
    }
    // A non-null remote URL (possibly empty) opts into a text-first calendar card.
    static View card(Context c,String remoteArt,Server server,JSONObject item,String title,String subtitle,String source,float progress,Runnable click,View.OnLongClickListener hold) {
        Glass.Panel panel=panel(c);
        LinearLayout row=new LinearLayout(c); row.setGravity(Gravity.CENTER_VERTICAL); int pad=Ui.dp(c,10); row.setPadding(pad,pad,pad,pad);
        ImageView image=new ImageView(c); image.setScaleType(ImageView.ScaleType.CENTER_CROP); image.setBackground(Ui.round(Ui.CARD,Ui.dp(c,10))); image.setClipToOutline(true);
        LinearLayout.LayoutParams art=new LinearLayout.LayoutParams(Ui.dp(c,remoteArt==null?116:58),Ui.dp(c,remoteArt==null?76:86));
        if(remoteArt!=null)art.rightMargin=Ui.dp(c,10);
        row.addView(image,art);
        if(remoteArt!=null) {
            image.setVisibility(View.GONE);
            if(!remoteArt.isEmpty()) ImgLoader.load(remoteArt,null,Ui.dp(c,116),image,new ImgLoader.Cb() {
                public void ok(android.graphics.Bitmap bitmap) { image.setVisibility(View.VISIBLE); }
                public void fail() { /* Keep the text-only layout. */ }
            });
        } else if(server!=null&&item!=null) {
            ResumeData.ImageRef ref=ResumeData.image(item); Map<String,String> headers=new LinkedHashMap<>(); headers.put("X-Emby-Authorization",EmbyApi.authHeader(server));
            if(!ref.tag.isEmpty()) ImgLoader.load(EmbyApi.imageUrl(server,ref.id,ref.type,ref.tag,480),headers,Ui.dp(c,116),image);
        } else { image.setImageDrawable(null); /* no fabricated artwork */ image.setContentDescription("Trakt 元数据，无本地封面"); }
        LinearLayout info=column(c); LinearLayout.LayoutParams ilp=new LinearLayout.LayoutParams(0,-2,1); if(remoteArt==null)ilp.leftMargin=Ui.dp(c,12); row.addView(info,ilp);
        TextView name=text(c,title,14,Ui.TEXT); name.setTypeface(null,1); name.setMaxLines(2); name.setEllipsize(android.text.TextUtils.TruncateAt.END); info.addView(name);
        TextView meta=text(c,subtitle,11.5f,Ui.TEXT_DIM); meta.setMaxLines(2); add(info,meta);
        TextView origin=text(c,source,10.5f,Ui.TEXT_MUTE); origin.setSingleLine(true); origin.setEllipsize(android.text.TextUtils.TruncateAt.END); add(info,origin);
        if(progress>0) { ProgressBar bar=new ProgressBar(c,null,android.R.attr.progressBarStyleHorizontal); bar.setMax(1000); bar.setProgress((int)(Math.min(1,progress)*1000)); bar.setProgressTintList(android.content.res.ColorStateList.valueOf(Ui.ACCENT)); LinearLayout.LayoutParams bp=new LinearLayout.LayoutParams(-1,Ui.dp(c,3)); bp.topMargin=Ui.dp(c,7); info.addView(bar,bp); }
        panel.addView(row,new FrameLayout.LayoutParams(-1,-2)); panel.setFocusable(true); panel.setClickable(true);
        panel.setContentDescription(title+"，"+subtitle+"，"+source+"，长按管理追更"); panel.setOnClickListener(v->click.run()); panel.setOnLongClickListener(hold); return panel;
    }
}
