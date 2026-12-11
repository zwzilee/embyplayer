package com.yamada.embypocket;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

/** A sibling of the home scene: one real nav-material surface unfolds downward. */
final class ServerSwitcher extends FrameLayout {
    interface Host {
        List<Server> servers();
        String activeServerId();
        boolean failed(String id);
        void selectServer(String id);
        void expansionChanged(boolean expanded);
    }
    private final Host host;
    private final Glass.Panel material;
    private final LinearLayout content,header,rows;
    private final TextView title;
    private final ServerIconView headerIcon;
    private String activeLabel="";
    private String rowKey;
    private Theme appliedTheme;
    private final ImageView arrow;
    private final ScrollView menu;
    private final List<View> failureRows=new ArrayList<>();
    private List<Server> servers=new ArrayList<>();
    private String selected="";
    private boolean expanded;
    private int safeTop,safeBottom;
    private ValueAnimator animation;
    ServerSwitcher(Context context,View scene,Host host){
        super(context);this.host=host;setClipChildren(false);setClipToPadding(false);
        UiStyle.protect(this);
        material=new Glass.Panel(context);material.setDeepTint(true);
        material.setClearDensity(0.30f);material.setBackdrop(scene);material.applyTheme(Theme.get());
        content=new LinearLayout(context);content.setOrientation(LinearLayout.VERTICAL);
        header=new LinearLayout(context);header.setGravity(Gravity.CENTER_VERTICAL);header.setPadding(dp(16),0,dp(12),0);
        headerIcon=new ServerIconView(context);headerIcon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams iconLp=new LinearLayout.LayoutParams(dp(28),dp(28));iconLp.rightMargin=dp(8);header.addView(headerIcon,iconLp);
        title=new TextView(context);title.setTextSize(12);title.setIncludeFontPadding(false);title.setSingleLine(true);title.setEllipsize(TextUtils.TruncateAt.END);
        header.addView(title,new LinearLayout.LayoutParams(0,-2,1));
        arrow=new ImageView(context);LinearLayout.LayoutParams arrowLp=new LinearLayout.LayoutParams(dp(16),dp(16));arrowLp.leftMargin=dp(8);header.addView(arrow,arrowLp);
        header.setOnClickListener(v->toggle());header.setContentDescription("展开服务器快速切换");header.setFocusable(true);
        content.addView(header,new LinearLayout.LayoutParams(-1,dp(44)));
        menu=new ScrollView(context);menu.setVerticalScrollBarEnabled(false);menu.setFillViewport(false);
        rows=new LinearLayout(context);rows.setOrientation(LinearLayout.VERTICAL);rows.setPadding(dp(6),0,dp(6),dp(8));
        menu.setOnScrollChangeListener((v,x,y,ox,oy)->material.invalidate());
        menu.addView(rows,new ScrollView.LayoutParams(-1,-2));menu.setVisibility(GONE);content.addView(menu,new LinearLayout.LayoutParams(-1,0,1));
        material.addView(content,new FrameLayout.LayoutParams(-1,-1));
        addView(material,new FrameLayout.LayoutParams(dp(150),dp(44)));
        setOnClickListener(v->collapse(true));setClickable(false);
        refresh();
    }
    private int dp(float value){return Ui.dp(getContext(),value);}
    void setInsets(int top,int bottom){safeTop=Math.max(0,top);safeBottom=Math.max(0,bottom);relayout(false);}
    boolean isExpanded(){return expanded;}
    void toggle(){if(expanded)collapse(true);else expand();}
    void refresh(){
        // Vault servers stay out of the quick switcher too.
        servers=new ArrayList<>();
        for (Server s : host.servers()) if (!Vault.hidden(s)) servers.add(s);
        selected=host.activeServerId();
        Server current=null;for(Server s:servers)if(s.id.equals(selected)){current=s;break;}
        if(current==null&&!servers.isEmpty())current=servers.get(0);
        activeLabel=current==null?"选择服务器":ServerLabels.displayName(current);
        title.setText(activeLabel);headerIcon.bindServer(current==null?null:current.id);updateHeaderDescription();
        StringBuilder key=new StringBuilder().append(selected).append('\u0001');
        for(Server s:servers)key.append(s.id).append('\u0001').append(ServerLabels.displayName(s)).append('\u0001');
        String next=key.toString();
        if(!next.equals(rowKey)){rowKey=next;buildRows();}
        updateAppearance();if(animation==null)relayout(false);
    }
    void refreshIcons(){
        headerIcon.refresh();
        for(int i=0;i<rows.getChildCount();i++){
            View row=rows.getChildAt(i);
            if(row instanceof LinearLayout)((ServerIconView)((LinearLayout)row).getChildAt(0)).refresh();
        }
    }
    private void updateHeaderDescription(){header.setContentDescription(activeLabel+(expanded?"，收起服务器快速切换":"，展开服务器快速切换"));}
    void applyTheme(){
        material.applyTheme(Theme.get());appliedTheme=Theme.get();updateAppearance();
    }
    private void updateAppearance(){
        if(appliedTheme!=Theme.get()){material.applyTheme(Theme.get());appliedTheme=Theme.get();}
        if(animation==null)material.setSurfaceRadius(expanded?22:Math.min(Theme.get().style.navRadius,22));
        title.setTextColor(host.failed(selected)?Ui.errorText(getContext()):Ui.TEXT);title.setTypeface(UiStyle.typeface(getContext(),false));
        arrow.setImageDrawable(new Chevron(Ui.TEXT_DIM));if(animation==null)arrow.setRotation(expanded?180:0);
        failureRows.clear();
        if(host.failed(selected))failureRows.add(header);
        for(int i=0;i<rows.getChildCount();i++) {
            View child=rows.getChildAt(i);if(!(child instanceof LinearLayout))continue;
            LinearLayout row=(LinearLayout)child;TextView name=(TextView)row.getChildAt(1);
            String id=i<servers.size()?servers.get(i).id:"";
            boolean on=Boolean.TRUE.equals(row.getTag()),failed=host.failed(id);
            name.setTextColor(failed?Ui.errorText(getContext()):on?Ui.ACCENT:Ui.TEXT);name.setTypeface(UiStyle.typeface(getContext(),on));
            if(row.getChildCount()>2)((ImageView)row.getChildAt(2)).setImageDrawable(new DetailIcons(DetailIcons.CHECK,failed?Ui.errorText(getContext()):Ui.ACCENT));
            row.setContentDescription(name.getText()+(on?"，当前服务器":"")+(failed?"，登录失败":""));
            if(failed)failureRows.add(row);
        }
        material.setFailureRegions(failureRows);
    }

    private void buildRows(){
        material.clearSelection();rows.removeAllViews();View selectedRow=null;
        for(Server s:servers){
            final String id=s.id;
            LinearLayout row=new LinearLayout(getContext());row.setGravity(Gravity.CENTER_VERTICAL);row.setPadding(dp(12),0,dp(12),0);
            boolean on=id.equals(selected);row.setTag(on);
            ServerIconView icon=new ServerIconView(getContext());icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);icon.bindServer(id);
            LinearLayout.LayoutParams iconLp=new LinearLayout.LayoutParams(dp(30),dp(30));iconLp.rightMargin=dp(10);row.addView(icon,iconLp);
            TextView name=new TextView(getContext());name.setText(ServerLabels.displayName(s));name.setSingleLine(true);name.setEllipsize(TextUtils.TruncateAt.END);name.setTextSize(13);name.setIncludeFontPadding(false);
            name.setTextColor(on?Ui.ACCENT:Ui.TEXT);name.setTypeface(UiStyle.typeface(getContext(),on));row.addView(name,new LinearLayout.LayoutParams(0,-2,1));
            if(on){ImageView check=new ImageView(getContext());check.setImageDrawable(new DetailIcons(DetailIcons.CHECK,Ui.ACCENT));row.addView(check,new LinearLayout.LayoutParams(dp(18),dp(18)));selectedRow=row;}
            row.setContentDescription(ServerLabels.displayName(s)+(on?"，当前服务器":"")+(host.failed(id)?"，登录失败":""));row.setOnClickListener(v->{collapse(false);if(!id.equals(selected))host.selectServer(id);refresh();});
            rows.addView(row,new LinearLayout.LayoutParams(-1,dp(48)));
        }
        if(servers.isEmpty()){
            TextView empty=new TextView(getContext());empty.setText("还没有添加服务器");empty.setTextSize(12);empty.setTextColor(Ui.TEXT_DIM);empty.setPadding(dp(12),dp(14),dp(12),dp(14));rows.addView(empty);
        }
        if(selectedRow!=null){final View on=selectedRow;material.post(()->{if(isAttachedToWindow()&&expanded&&on.getParent()==rows)material.select(on,false);});}
    }
    private void expand(){
        refresh();expanded=true;setClickable(true);menu.setVisibility(VISIBLE);menu.setAlpha(0f);
        updateHeaderDescription();host.expansionChanged(true);animateTo(true);
    }
    void collapse(boolean animate){
        if(!expanded)return;expanded=false;setClickable(false);updateHeaderDescription();host.expansionChanged(false);
        material.clearSelection();
        if(animate)animateTo(false);else{if(animation!=null){animation.cancel();animation=null;}menu.setVisibility(GONE);relayout(false);}
    }
    private void relayout(boolean ignored){
        if(getWidth()<=0||getHeight()<=0)return;
        ServerSwitcherGeometry.Box b=bounds(expanded);
        FrameLayout.LayoutParams lp=(FrameLayout.LayoutParams)material.getLayoutParams();lp.leftMargin=b.left+startInset;lp.topMargin=b.top;lp.width=b.width;lp.height=b.height;material.setLayoutParams(lp);
        menu.setVisibility(expanded?VISIBLE:GONE);menu.setAlpha(1f);arrow.setRotation(expanded?180:0);
        material.setSurfaceRadius(expanded?22:Math.min(Theme.get().style.navRadius,22));material.refresh();
    }
    private int startInset;
    void setStartInset(int px){startInset=Math.max(0,px);relayout(false);}
    private ServerSwitcherGeometry.Box bounds(boolean opened){
        int nameWidth=Math.round(title.getPaint().measureText(title.getText().toString()))+dp(36);
        int density=Math.round(getResources().getDisplayMetrics().density*100);
        return ServerSwitcherGeometry.bounds(getWidth(),getHeight(),safeTop,safeBottom,nameWidth,servers.size(),opened,density);
    }
    private void animateTo(boolean opened){
        if(animation!=null){animation.cancel();animation=null;}
        if(getWidth()<=0||getHeight()<=0||!Theme.get().style.animations){relayout(false);return;}
        final ServerSwitcherGeometry.Box target=bounds(opened);
        final FrameLayout.LayoutParams start=(FrameLayout.LayoutParams)material.getLayoutParams();
        final int w=start.width,h=start.height;final float alpha=menu.getAlpha(),rotation=arrow.getRotation();
        final ValueAnimator a=ValueAnimator.ofFloat(0,1);animation=a;menu.setVisibility(VISIBLE);
        a.setDuration(Math.round(260/Math.max(.5f,Math.min(2f,Theme.get().style.animationSpeed))));
        a.setInterpolator(new android.view.animation.PathInterpolator(.20f,.80f,.20f,1f));
        a.addUpdateListener(value->{float f=(Float)value.getAnimatedValue();FrameLayout.LayoutParams lp=(FrameLayout.LayoutParams)material.getLayoutParams();
            lp.width=ServerSwitcherGeometry.mix(w,target.width,f);lp.height=ServerSwitcherGeometry.mix(h,target.height,f);lp.leftMargin=target.left+startInset;lp.topMargin=target.top;material.setLayoutParams(lp);
            menu.setAlpha(alpha+((opened?1f:0f)-alpha)*f);arrow.setRotation(rotation+((opened?180f:0f)-rotation)*f);material.refresh();
        });
        a.addListener(new android.animation.AnimatorListenerAdapter(){@Override public void onAnimationEnd(android.animation.Animator animator){if(animation!=a)return;animation=null;relayout(false);
            if(expanded){for(int i=0;i<rows.getChildCount();i++)if(Boolean.TRUE.equals(rows.getChildAt(i).getTag())){material.select(rows.getChildAt(i),true);break;}}
        }});a.start();
    }
    @Override protected void onSizeChanged(int w,int h,int ow,int oh){super.onSizeChanged(w,h,ow,oh);if(animation!=null){animation.cancel();animation=null;}relayout(false);}
    @Override protected void onDetachedFromWindow(){if(animation!=null){animation.cancel();animation=null;}expanded=false;setClickable(false);super.onDetachedFromWindow();}
    void dispose(){collapse(false);material.setBackdrop(null);}
    private static final class Chevron extends Drawable {
        final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        Chevron(int color){paint.setColor(color);paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(1.7f);paint.setStrokeCap(Paint.Cap.ROUND);paint.setStrokeJoin(Paint.Join.ROUND);}
        @Override public void draw(Canvas c){int save=c.save();c.translate(getBounds().left,getBounds().top);c.scale(getBounds().width()/16f,getBounds().height()/16f);c.drawLine(3,6,8,11,paint);c.drawLine(8,11,13,6,paint);c.restoreToCount(save);}
        @Override public void setAlpha(int a){paint.setAlpha(a);}@Override public void setColorFilter(ColorFilter f){paint.setColorFilter(f);}@Override public int getOpacity(){return PixelFormat.TRANSLUCENT;}
    }
}
