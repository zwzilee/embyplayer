package com.yamada.embypocket;

import android.content.Context;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Wide artwork with one caption underneath; text never overlaps text already baked into the image. */
final class HomeLibraryCard extends LinearLayout {
    final FrameLayout picture;
    final ImageView image;
    final TextView name;
    private final TextView placeholder;
    private String geometry="";
    private long styled=-1;
    HomeLibraryCard(Context context,String title) {
        super(context);setOrientation(VERTICAL);setClipChildren(false);
        picture=new FrameLayout(context);
        picture.setClipToOutline(true);
        UiStyle.role(picture,"home.libraryCard");
        addView(picture,new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT,
                Ui.dp(context,Theme.get().style.libraryCardHeight)));
        placeholder=new TextView(context);placeholder.setText("LIBRARY");
        placeholder.setTextSize(15);placeholder.setLetterSpacing(.12f);
        placeholder.setGravity(Gravity.CENTER);placeholder.setTextColor(Theme.get().textDim);
        UiStyle.role(placeholder,"home.caption");
        picture.addView(placeholder,new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.MATCH_PARENT));
        image=new ImageView(context);image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        picture.addView(image,new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.MATCH_PARENT));
        name=new TextView(context);name.setText(title);name.setTextSize(14);
        name.setTextColor(Theme.get().text);name.setTypeface(null,android.graphics.Typeface.BOLD);
        name.setMaxLines(2);name.setEllipsize(TextUtils.TruncateAt.END);name.setIncludeFontPadding(false);
        UiStyle.role(name,"home.libraryName");
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT);
        lp.topMargin=Ui.gap(context,9);addView(name,lp);
        setClickable(true);setFocusable(true);setContentDescription(title+"，打开媒体库");
        applyStyle();
    }
    void applyStyle() {
        StyleTokens s=Theme.get().style;
        String key=s.libraryCardWidth+":"+s.libraryCardHeight+":"+s.spacingScale+":"+s.showLibraryNames;
        if(!key.equals(geometry)) {
            geometry=key;
            picture.getLayoutParams().height=Ui.dp(getContext(),s.libraryCardHeight);
            picture.requestLayout();
            LinearLayout.LayoutParams label=(LinearLayout.LayoutParams)name.getLayoutParams();
            label.topMargin=Ui.gap(getContext(),9);name.setLayoutParams(label);
        }
        name.setVisibility(s.showLibraryNames?VISIBLE:GONE);
        placeholder.setTextColor(Theme.get().textDim);
        UiStyle.applyTree(this,"home");
        if(styled!=Theme.revision()) {
            styled=Theme.revision();
            picture.setForeground(new RippleDrawable(ColorStateList.valueOf(Ui.alpha(Theme.get().accent,.16f)),
                    null,Ui.round(0xFFFFFFFF,Ui.dp(getContext(),s.cardRadius))));
        }
    }
    void focus(float slot) {
        name.setAlpha(Math.max(0f,1f-Math.abs(slot)*3.5f));
    }
    void artworkReady() { placeholder.setVisibility(GONE); }
}
