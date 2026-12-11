package com.yamada.embypocket;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.animation.PathInterpolator;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Stable centered empty state with a gentle one-shot settle entrance. */
final class EmptyStateView extends LinearLayout {
    private final TextView title,caption;
    private boolean settledOnce;
    EmptyStateView(Context context,String text,String hint){
        super(context);setOrientation(VERTICAL);setGravity(Gravity.CENTER);
        setPadding(Ui.dp(context,24),Ui.dp(context,18),Ui.dp(context,24),Ui.dp(context,18));
        UiStyle.protect(this);
        title=new TextView(context);title.setText(text);title.setTextSize(14);title.setGravity(Gravity.CENTER);title.setIncludeFontPadding(false);
        addView(title,new LayoutParams(-1,-2));
        caption=new TextView(context);caption.setText(hint==null?"":hint);caption.setTextSize(12);caption.setGravity(Gravity.CENTER);caption.setIncludeFontPadding(false);
        caption.setVisibility(hint==null||hint.isEmpty()?View.GONE:View.VISIBLE);
        LayoutParams lp=new LayoutParams(-1,-2);lp.topMargin=Ui.dp(context,12);addView(caption,lp);
        applyStyle();
    }
    @Override protected void onAttachedToWindow(){
        super.onAttachedToWindow();
        if(settledOnce)return;
        settledOnce=true;
        setAlpha(0f);
        if(Theme.get().style.animations){
            setTranslationY(Ui.dp(getContext(),12));
            animate().alpha(1f).translationY(0f).setDuration(320)
                    .setInterpolator(new PathInterpolator(0.23f,1f,0.32f,1f)).start();
        }else{
            animate().alpha(1f).setDuration(150).start();
        }
    }
    void applyStyle(){title.setTextColor(Ui.TEXT_DIM);title.setTypeface(UiStyle.typeface(getContext(),false));caption.setTextColor(Ui.TEXT_MUTE);caption.setTypeface(UiStyle.typeface(getContext(),false));}
    boolean fit(int available){int height=Math.max(0,available);if(getMinimumHeight()==height)return false;setMinimumHeight(height);return true;}
}
