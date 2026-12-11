package com.yamada.embypocket;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** Danmaku source list page (a real page, not a dialog/overlay). */
public final class DanmakuSourcesPage extends FrameLayout {

    private final Activity activity;
    private final Runnable onClose;
    private ScrollView scroll;
    private boolean editing;
    private int editingIndex=-1;
    /** Panels currently in the tree, so a late backdrop injection reaches all of them. */
    private final List<Glass.Panel> panels=new ArrayList<>();
    private View backdrop;

    public DanmakuSourcesPage(Activity activity,Runnable onClose){
        super(activity);
        this.activity=activity;
        this.onClose=onClose;
        setBackgroundColor(Color.TRANSPARENT);
        renderList();
    }

    public void reload(){if(!editing)renderList();}

    private int dp(int v){return Math.round(activity.getResources().getDisplayMetrics().density*v);}

    private TextView text(String s,int size,int color,boolean bold){
        TextView t=new TextView(activity);
        t.setText(s);t.setTextSize(size);t.setTextColor(color);
        if(bold)t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private Glass.Panel panel(boolean failed){
        Glass.Panel p=new Glass.Panel(activity);
        p.setSurfaceRadius(18);
        p.applyTheme(failed?ServerConnections.failureTheme(Theme.get()):Theme.get());
        p.setBackground(Ui.round(Color.TRANSPARENT,dp(18)));
        p.setClipToOutline(true);
        if(backdrop!=null)p.setBackdrop(backdrop);
        panels.add(p);
        return p;
    }

    /** Same sibling-wallpaper contract as SettingsPage: sample the real backdrop, never this page. */
    void setBackdrop(View view){
        View parent=this;
        while(parent!=null){
            if(parent==view)throw new IllegalArgumentException("Use an independent wallpaper backdrop");
            parent=parent.getParent() instanceof View?(View)parent.getParent():null;
        }
        backdrop=view;
        for(Glass.Panel p:panels)p.setBackdrop(view);
    }

    private void dropPanels(){
        for(Glass.Panel p:panels)p.setBackdrop(null);
        panels.clear();
    }

    private void renderList(){
        editing=false;editingIndex=-1;
        dropPanels();
        setBackgroundColor(Color.TRANSPARENT);
        removeAllViews();
        List<DanmakuSources.Source> all=DanmakuSources.list(activity);
        scroll=new ScrollView(activity);
        LinearLayout content=new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(18),dp(18),dp(18),dp(18));

        LinearLayout header=new LinearLayout(activity);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView back=text("‹ 返回",16,Ui.TEXT,false);
        back.setPadding(dp(4),dp(10),dp(12),dp(10));
        back.setOnClickListener(v->{if(onClose!=null)onClose.run();});
        header.addView(back,new LinearLayout.LayoutParams(-2,-2));
        TextView title=text("弹幕 API",24,Ui.TEXT,true);
        header.addView(title,new LinearLayout.LayoutParams(0,-2,1f));
        TextView testAll=text("全部测试",14,Ui.TEXT,false);
        testAll.setPadding(dp(8),dp(10),dp(4),dp(10));
        testAll.setOnClickListener(v->{testAll.setText("测试中…");DanmakuSources.probeAll(activity,this::renderList);});
        header.addView(testAll,new LinearLayout.LayoutParams(-2,-2));
        LinearLayout.LayoutParams hp=new LinearLayout.LayoutParams(-1,-2);hp.bottomMargin=dp(18);
        content.addView(header,hp);

        if(all.isEmpty()){
            Glass.Panel empty=panel(false);
            TextView none=text("还没有弹幕源，点下方添加",14,Ui.TEXT_DIM,false);
            none.setPadding(dp(20),dp(30),dp(20),dp(30));
            empty.addView(none,new FrameLayout.LayoutParams(-1,-2));
            content.addView(empty,new LinearLayout.LayoutParams(-1,-2));
        }

        for(int i=0;i<all.size();i++){
            final int index=i;
            final DanmakuSources.Source src=all.get(i);
            String state=src.state==null?DanmakuSources.STATE_UNKNOWN:src.state;
            boolean down=DanmakuSources.STATE_DOWN.equals(state);
            Glass.Panel row=panel(down);
            LinearLayout body=new LinearLayout(activity);
            body.setOrientation(LinearLayout.VERTICAL);
            body.setPadding(dp(16),dp(14),dp(16),dp(14));

            LinearLayout line=new LinearLayout(activity);
            line.setGravity(Gravity.CENTER_VERTICAL);
            View dot=new View(activity);
            dot.setBackground(Ui.round(DanmakuSources.STATE_OK.equals(state)?Ui.successText(activity):(down?Ui.errorText(activity):Ui.TEXT_DIM),dp(5)));
            LinearLayout.LayoutParams dlp=new LinearLayout.LayoutParams(dp(10),dp(10));dlp.rightMargin=dp(10);
            line.addView(dot,dlp);
            String label=(src.name==null||src.name.trim().length()==0)?src.host():src.name;
            line.addView(text(label,16,Ui.TEXT,true),new LinearLayout.LayoutParams(0,-2,1f));
            line.addView(text(state,12,Ui.TEXT_DIM,false),new LinearLayout.LayoutParams(-2,-2));
            body.addView(line,new LinearLayout.LayoutParams(-1,-2));

            TextView host=text(src.host(),12,Ui.TEXT_DIM,false);
            LinearLayout.LayoutParams hlp=new LinearLayout.LayoutParams(-1,-2);hlp.topMargin=dp(5);
            body.addView(host,hlp);

            LinearLayout actions=new LinearLayout(activity);
            actions.setGravity(Gravity.END);
            TextView edit=text("编辑",14,Ui.TEXT,false);
            edit.setPadding(dp(10),dp(8),dp(10),dp(8));
            edit.setOnClickListener(v->renderEditor(index));
            TextView del=text("删除",14,Ui.TEXT_DIM,false);
            del.setPadding(dp(10),dp(8),dp(4),dp(8));
            del.setOnClickListener(v->{
                List<DanmakuSources.Source> cur=DanmakuSources.list(activity);
                if(index>=0&&index<cur.size()){cur.remove(index);DanmakuSources.save(activity,cur);}
                renderList();
            });
            actions.addView(edit,new LinearLayout.LayoutParams(-2,-2));
            actions.addView(del,new LinearLayout.LayoutParams(-2,-2));
            LinearLayout.LayoutParams alp=new LinearLayout.LayoutParams(-1,-2);alp.topMargin=dp(6);
            body.addView(actions,alp);

            row.addView(body,new FrameLayout.LayoutParams(-1,-2));
            LinearLayout.LayoutParams rp=new LinearLayout.LayoutParams(-1,-2);rp.bottomMargin=dp(12);
            content.addView(row,rp);
        }

        Glass.Panel add=panel(false);
        TextView addText=text("＋ 添加弹幕源",16,Ui.TEXT,true);
        addText.setGravity(Gravity.CENTER);
        addText.setPadding(dp(16),dp(18),dp(16),dp(18));
        addText.setOnClickListener(v->renderEditor(-1));
        add.addView(addText,new FrameLayout.LayoutParams(-1,-2));
        content.addView(add,new LinearLayout.LayoutParams(-1,-2));

        scroll.addView(content,new ScrollView.LayoutParams(-1,-2));
        addView(scroll,new FrameLayout.LayoutParams(-1,-1));
    }

    private void renderEditor(int index){
        editing=true;editingIndex=index;
        dropPanels();
        setBackgroundColor(Color.TRANSPARENT);
        removeAllViews();
        List<DanmakuSources.Source> all=DanmakuSources.list(activity);
        DanmakuSources.Source src=(index>=0&&index<all.size())?all.get(index):new DanmakuSources.Source("","","","");

        ScrollView sc=new ScrollView(activity);
        LinearLayout content=new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(18),dp(18),dp(18),dp(18));

        content.addView(text(index>=0?"编辑弹幕源":"添加弹幕源",22,Ui.TEXT,true),new LinearLayout.LayoutParams(-1,-2));

        // Only two inputs are asked for: a display name and the API endpoint.
        EditText name=field("弹幕名称（留空用域名）",src.name,false);
        EditText url=field("弹幕接口",src.url,false);
        content.addView(name,fieldParams());
        content.addView(url,fieldParams());

        LinearLayout actions=new LinearLayout(activity);
        actions.setGravity(Gravity.END);
        TextView test=text("测试",15,Ui.TEXT,false);
        test.setPadding(dp(12),dp(12),dp(12),dp(12));
        test.setOnClickListener(v->{
            final String pu=url.getText().toString().trim();
            if(pu.length()==0){url.setHint("接口地址不能为空");url.setHintTextColor(Ui.errorText(activity));return;}
            test.setText("测试中…");
            test.setTextColor(Ui.TEXT_DIM);
            new Thread(() -> {
                boolean ok=DanmakuSources.probe(activity,new DanmakuSources.Source(pu,"","",""));
                post(() -> {test.setText(ok?"测试：可达":"测试：不可达");test.setTextColor(ok?Ui.successText(activity):Ui.errorText(activity));});
            }).start();
        });
        TextView cancel=text("取消",15,Ui.TEXT_DIM,false);
        cancel.setPadding(dp(12),dp(12),dp(12),dp(12));
        cancel.setOnClickListener(v->renderList());
        TextView save=text("保存",15,Ui.TEXT,true);
        save.setPadding(dp(12),dp(12),dp(12),dp(12));
        save.setOnClickListener(v->{
            List<DanmakuSources.Source> cur=DanmakuSources.list(activity);
            String u=url.getText().toString().trim();
            String n=name.getText().toString().trim();
            if(u.length()==0){url.setHint("接口地址不能为空");url.setHintTextColor(Ui.errorText(activity));return;}
            DanmakuSources.Source target;
            if(index>=0&&index<cur.size()){
                target=cur.get(index);
                target.url=u;
                // appId/appSecret stay untouched: they are no longer edited here.
            }else{
                target=new DanmakuSources.Source(u,n,"","");
                cur.add(target);
            }
            target.name=n.length()==0?target.host():n;
            DanmakuSources.save(activity,cur);
            renderList();
        });
        actions.addView(test,new LinearLayout.LayoutParams(-2,-2));
        actions.addView(cancel,new LinearLayout.LayoutParams(-2,-2));
        actions.addView(save,new LinearLayout.LayoutParams(-2,-2));
        LinearLayout.LayoutParams alp=new LinearLayout.LayoutParams(-1,-2);alp.topMargin=dp(10);
        content.addView(actions,alp);

        sc.addView(content,new ScrollView.LayoutParams(-1,-2));
        addView(sc,new FrameLayout.LayoutParams(-1,-1));
    }

    private EditText field(String hint,String value,boolean secret){
        EditText e=new EditText(activity);
        e.setHint(hint);
        e.setText(value==null?"":value);
        e.setTextSize(14f);
        e.setSingleLine(true);
        e.setHintTextColor(Ui.TEXT_MUTE);
        e.setTextColor(Ui.TEXT);
        UiStyle.role(e,"servers.input");
        e.setBackground(Ui.inputSurface(activity));
        e.setPadding(dp(12),dp(13),dp(12),dp(13));
        if(secret)e.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
        return e;
    }

    private LinearLayout.LayoutParams fieldParams(){
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);
        p.topMargin=dp(10);
        return p;
    }

    /** true when this page consumed the back press. */
    public boolean back(){
        if(editing){renderList();return true;}
        return false;
    }
}
